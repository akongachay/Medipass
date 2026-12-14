package vn.medipass.android

import android.content.Context
import android.util.Log
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MultipartBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import retrofit2.HttpException
import java.io.IOException
import java.util.concurrent.TimeUnit

class DocumentSyncWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {
    override suspend fun doWork(): Result {
        val id = inputData.getString(KEY_RECORD_ID) ?: return Result.failure()
        val app = applicationContext as MediPassApplication
        val owner = try {
            app.api.currentUser().email
        } catch (error: CancellationException) {
            throw error
        } catch (error: HttpException) {
            if (error.code() >= 500) return Result.retry()
            return Result.failure()
        } catch (error: IOException) {
            return Result.retry()
        } catch (error: Exception) {
            Log.e(TAG, "Could not identify the authenticated account for document sync.", error)
            return Result.failure()
        }
        val record = withContext(Dispatchers.IO) {
            app.database.healthRecordDao().findById(id, owner)
        } ?: return Result.success()
        if (record.serverDocumentId != null) return Result.success()

        return try {
            val encryptedPath = record.encryptedFilePath
                ?: return Result.failure()
            val plaintext = withContext(Dispatchers.IO) { app.vault.decryptDocument(encryptedPath) }
            try {
                val (contentType, fileName) = documentMedia(plaintext, id)
                val part = MultipartBody.Part.createFormData(
                    "file",
                    fileName,
                    plaintext.toRequestBody(contentType.toMediaTypeOrNull())
                )
                val response = app.api.uploadDocument(
                    app.api.csrf().token,
                    record.title.toRequestBody("text/plain".toMediaTypeOrNull()),
                    record.type.toRequestBody("text/plain".toMediaTypeOrNull()),
                    id.toRequestBody("text/plain".toMediaTypeOrNull()),
                    record.visitDate.orEmpty().toRequestBody("text/plain".toMediaTypeOrNull()),
                    record.facilityName.orEmpty().toRequestBody("text/plain".toMediaTypeOrNull()),
                    record.diagnosis.orEmpty().toRequestBody("text/plain".toMediaTypeOrNull()),
                    part
                )
                withContext(Dispatchers.IO) {
                    app.database.healthRecordDao().markUploaded(id, owner, response.id)
                }
                Result.success()
            } finally {
                plaintext.fill(0)
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: IOException) {
            Log.w(TAG, "Document upload will retry for record $id.", error)
            Result.retry()
        } catch (error: HttpException) {
            if (error.code() >= 500) {
                Log.w(TAG, "Document upload server error; retrying record $id.", error)
                Result.retry()
            } else {
                Log.e(TAG, "Document upload rejected for record $id (HTTP ${error.code()}).", error)
                Result.failure()
            }
        } catch (error: Exception) {
            Log.e(TAG, "Document upload failed for record $id.", error)
            Result.failure()
        }
    }

    companion object {
        private const val TAG = "DocumentSyncWorker"
        private const val KEY_RECORD_ID = "record_id"

        private fun documentMedia(bytes: ByteArray, id: String): Pair<String, String> {
            if (bytes.size >= 5 && bytes[0] == '%'.code.toByte() && bytes[1] == 'P'.code.toByte() &&
                bytes[2] == 'D'.code.toByte() && bytes[3] == 'F'.code.toByte() && bytes[4] == '-'.code.toByte()) {
                return "application/pdf" to "$id.pdf"
            }
            if (bytes.size >= 8 && bytes[0] == 0x89.toByte() && bytes[1] == 'P'.code.toByte() &&
                bytes[2] == 'N'.code.toByte() && bytes[3] == 'G'.code.toByte()) {
                return "image/png" to "$id.png"
            }
            return "image/jpeg" to "$id.jpg"
        }

        fun enqueue(context: Context, recordId: String) {
            val request = OneTimeWorkRequestBuilder<DocumentSyncWorker>()
                .setInputData(Data.Builder().putString(KEY_RECORD_ID, recordId).build())
                .setConstraints(
                    Constraints.Builder()
                        .setRequiredNetworkType(NetworkType.CONNECTED)
                        .build()
                )
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(
                "document-sync-$recordId",
                ExistingWorkPolicy.REPLACE,
                request
            )
        }
    }
}
