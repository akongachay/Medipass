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
import retrofit2.HttpException
import java.io.IOException
import java.util.concurrent.TimeUnit
import vn.medipass.android.api.PushTokenInput

class PushTokenWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val token = inputData.getString(KEY_TOKEN) ?: return Result.failure()
        val app = applicationContext as MediPassApplication
        return try {
            val csrf = app.api.csrf().token
            app.api.registerDevice(csrf, app.deviceIdentity.registration())
            app.api.reportDeviceSignals(csrf, DeviceRiskSignals.current())
            app.api.registerPushToken(csrf, PushTokenInput(app.deviceIdentity.id, token))
            Result.success()
        } catch (error: CancellationException) {
            throw error
        } catch (error: IOException) {
            Log.w(TAG, "FCM token registration will retry.", error)
            Result.retry()
        } catch (error: HttpException) {
            if (error.code() >= 500) {
                Log.w(TAG, "FCM token registration server error; retrying.", error)
                Result.retry()
            } else {
                Log.e(TAG, "FCM token registration rejected (HTTP ${error.code()}).", error)
                Result.failure()
            }
        } catch (error: Exception) {
            Log.e(TAG, "FCM token registration failed.", error)
            Result.failure()
        }
    }

    companion object {
        private const val TAG = "PushTokenWorker"
        private const val KEY_TOKEN = "fcm_token"

        fun enqueue(context: Context, token: String) {
            val request = OneTimeWorkRequestBuilder<PushTokenWorker>()
                .setInputData(Data.Builder().putString(KEY_TOKEN, token).build())
                .setConstraints(
                    Constraints.Builder()
                        .setRequiredNetworkType(NetworkType.CONNECTED)
                        .build()
                )
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(
                "push-token-registration",
                ExistingWorkPolicy.REPLACE,
                request
            )
        }
    }
}
