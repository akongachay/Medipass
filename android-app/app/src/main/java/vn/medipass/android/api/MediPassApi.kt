package vn.medipass.android.api

import vn.medipass.android.BuildConfig
import android.content.Context
import com.google.gson.annotations.SerializedName
import okhttp3.OkHttpClient
import okhttp3.MultipartBody
import okhttp3.RequestBody
import okhttp3.Interceptor
import okhttp3.ResponseBody
import retrofit2.Retrofit
import retrofit2.Response
import retrofit2.converter.gson.GsonConverterFactory
import retrofit2.http.Multipart
import retrofit2.http.Part
import retrofit2.http.PartMap
import retrofit2.http.Streaming
import retrofit2.http.Field
import retrofit2.http.FormUrlEncoded
import retrofit2.http.GET
import retrofit2.http.Header
import retrofit2.http.POST
import retrofit2.http.PUT
import retrofit2.http.DELETE
import retrofit2.http.Path
import retrofit2.http.Body

data class CsrfResponse(val token: String)
data class LoginResponse(val ok: Boolean = true)
data class CurrentUser(
    val email: String,
    val fullName: String = "",
    val facilityName: String = "",
    val roles: List<String> = emptyList(),
    val consentWithdrawn: Boolean = false
)
data class RecordInput(
    val title: String,
    val type: String,
    val date: String,
    val place: String,
    val diagnosis: String
)
data class RecordUpdateInput(
    val title: String,
    val type: String,
    val date: String,
    val place: String,
    val diagnosis: String,
    val version: Long
)
data class MedicationItemInput(
    val name: String,
    val activeIngredient: String,
    val strength: String,
    val form: String,
    val doseAmount: Double,
    val doseUnit: String,
    val timesPerDay: Int,
    val durationDays: Int,
    val instructions: String
)
data class PrescriptionInput(
    val title: String,
    val date: String,
    val place: String,
    val diagnosis: String,
    val prescriber: String,
    val medications: List<MedicationItemInput>
)
data class MedicationItem(
    val name: String,
    val activeIngredient: String = "",
    val strength: String = "",
    val form: String = "",
    val doseAmount: Double = 0.0,
    val doseUnit: String = "",
    val timesPerDay: Int = 0,
    val durationDays: Int = 0,
    val instructions: String = ""
)
data class LabResultInput(
    val title: String,
    val sampleDate: String,
    val facilityName: String,
    val testName: String,
    val value: Double,
    val unit: String,
    val referenceLow: Double?,
    val referenceHigh: Double?
)
data class LabResult(
    val testName: String,
    val value: Double,
    val unit: String,
    val referenceLow: Double? = null,
    val referenceHigh: Double? = null,
    val flag: String = "UNKNOWN"
)
data class ApiRecord(
    val id: String,
    val title: String,
    val type: String,
    val date: String? = null,
    val place: String? = null,
    val diagnosis: String? = null,
    val content: String? = null,
    val version: Long = 0,
    val editable: Boolean = true,
    val prescriber: String? = null,
    val medications: List<MedicationItem> = emptyList(),
    val labResult: LabResult? = null
)
data class ShareInput(
    val scopes: List<String>,
    val durationMinutes: Int,
    val allowDoctorNotes: Boolean = false,
    val qrTtlMinutes: Int = 5,
    val maxViews: Int? = null,
    val lookbackMonths: Int? = null,
    val selectedRecordIds: List<String>? = null,
    val selectedDocumentIds: List<String>? = null
)
data class ShareResponse(
    val id: String,
    val token: String,
    val shareUrl: String = "",
    val qrDataUrl: String,
    val expiresAt: String,
    val qrExpiresAt: String = "",
    val qrTtlMinutes: Int = 5,
    val maxViews: Int? = null,
    val lookbackMonths: Int? = null,
    val selectedCount: Int = 0,
    val status: String,
    val allowDoctorNotes: Boolean = false
)
data class ShareSession(
    val id: String,
    val owner: String = "",
    val doctor: String = "",
    val doctorName: String = "",
    val doctorFacility: String = "",
    val scopes: List<String> = emptyList(),
    val status: String = "",
    val requested: Boolean = false,
    val approved: Boolean = false,
    val allowDoctorNotes: Boolean = false,
    val revoked: Boolean = false,
    val qrExpired: Boolean = false,
    val createdAt: String = "",
    val qrExpiresAt: String = "",
    val scannedAt: String? = null,
    val approvalExpiresAt: String? = null,
    val approvedAt: String? = null,
    val deniedAt: String? = null,
    val revokedAt: String? = null,
    val expiresAt: String = "",
    val decisionReason: String? = null,
    val verificationCode: String? = null,
    val durationMinutes: Int? = null,
    val qrTtlMinutes: Int? = null,
    val maxViews: Int? = null,
    val viewCount: Int = 0,
    val accessedItemCount: Int = 0,
    val lastAccessedAt: String? = null,
    val lookbackMonths: Int? = null,
    val selectedCount: Int = 0,
    val extensionRequestedMinutes: Int? = null,
    val extensionRequestedAt: String? = null
)
data class PatientProfile(
    val bloodType: String = "",
    val allergies: String = "",
    val chronicConditions: String = "",
    val currentMedications: String = "",
    val emergencyContactName: String = "",
    val emergencyContactPhone: String = "",
    val updatedAt: String = "",
    val exists: Boolean = false
)
data class ProfileInput(
    val bloodType: String,
    val allergies: String,
    val chronicConditions: String,
    val currentMedications: String,
    val emergencyContactName: String,
    val emergencyContactPhone: String
)
data class HealthDocument(
    val id: String,
    val title: String,
    val type: String,
    val contentType: String,
    val fileName: String,
    val createdAt: String,
    val visitDate: String? = null,
    val facilityName: String? = null,
    val diagnosis: String? = null
)
data class Reminder(
    val id: String,
    val type: String,
    val title: String,
    val details: String = "",
    val dueAt: String,
    val repeatDaily: Boolean = false,
    val times: List<String> = emptyList(),
    val daysOfWeek: List<Int> = emptyList(),
    val startDate: String = "",
    val endDate: String = "",
    val timeZone: String = "UTC"
)
data class ReminderInput(
    val type: String,
    val title: String,
    val details: String,
    val dueAt: String,
    val repeatDaily: Boolean,
    val times: List<String> = emptyList(),
    val daysOfWeek: List<Int> = emptyList(),
    val startDate: String = "",
    val endDate: String = "",
    val timeZone: String = "UTC"
)
data class DoseLog(
    val id: String,
    val reminderId: String,
    val title: String,
    val scheduledAt: String,
    val status: String,
    val snoozeCount: Int = 0,
    val snoozedUntil: String? = null
)
data class SnoozeInput(val minutes: Int)
data class AdherenceDay(
    val date: String,
    val taken: Int = 0,
    val skipped: Int = 0,
    val missed: Int = 0,
    val pending: Int = 0,
    val snoozed: Int = 0
)
data class AdherenceSummary(
    val days: Int = 7,
    val taken: Int = 0,
    val skipped: Int = 0,
    val missed: Int = 0,
    val pending: Int = 0,
    val snoozed: Int = 0,
    val adherencePercent: Int? = null,
    val byDay: List<AdherenceDay> = emptyList()
)
data class FamilyMember(
    val id: String,
    val displayName: String,
    val relationship: String,
    val dateOfBirth: String = "",
    val bloodType: String = "",
    val allergies: String = "",
    val notes: String = "",
    val createdAt: String = ""
)
data class FamilyMemberInput(
    val displayName: String,
    val relationship: String,
    val dateOfBirth: String = "",
    val bloodType: String = "",
    val allergies: String = "",
    val notes: String = ""
)
data class Appointment(
    val id: String,
    val title: String,
    val facilityName: String,
    val doctorName: String = "",
    val department: String = "",
    val purpose: String = "",
    val preparation: String = "",
    val startsAt: String,
    val status: String
)
data class AppointmentInput(
    val title: String,
    val startsAt: String,
    val facilityName: String,
    val doctorName: String = "",
    val department: String = "",
    val purpose: String = "",
    val preparation: String = ""
)
data class AppointmentStatusInput(val status: String)
data class DoctorContribution(
    val id: String,
    val shareId: String,
    val doctor: String,
    val type: String,
    val title: String,
    val content: String,
    val status: String,
    val createdAt: String,
    val reviewedAt: String? = null
)
data class ContributionInput(val type: String, val title: String, val content: String)
data class ScanResponse(
    val id: String,
    val patient: String,
    val doctorName: String = "",
    val doctorFacility: String = "",
    val verificationCode: String = "",
    val approvalExpiresAt: String = "",
    val status: String
)
data class ReasonInput(val reason: String? = null)
data class ExtensionInput(val minutes: Int)
data class RevokeAllResponse(val status: String = "", val revokedCount: Int = 0)
data class SharedBundleResponse(
    val share: ShareSession,
    val profile: PatientProfile? = null,
    val records: List<ApiRecord> = emptyList(),
    val documents: List<HealthDocument> = emptyList()
)
data class AuditIntegrity(val valid: Boolean = false, val events: Int = 0)
data class PushTokenInput(val deviceId: String, val token: String)
data class AccessEvent(
    val sequence: Long,
    val at: String,
    val actor: String,
    val action: String,
    val resource: String,
    val device: String = "Unknown device"
)
data class SecurityAlert(
    val id: Long,
    val category: String,
    val severity: String,
    val source: String,
    val description: String,
    val createdAt: String,
    val lastSeenAt: String,
    val occurrences: Int,
    val acknowledged: Boolean
)
data class MessageResponse(val message: String = "", val status: String = "")
data class OtpInput(val email: String, val code: String)
data class PasswordResetInput(val email: String, val code: String, val newPassword: String)
data class AccountSummary(
    val id: Long,
    val email: String,
    val fullName: String,
    val role: String,
    val status: String,
    val facilityName: String? = null,
    val licenseNumber: String? = null,
    val licenseDocumentName: String? = null,
    val licenseDocumentType: String? = null,
    val hasLicenseDocument: Boolean = false,
    val reviewNote: String? = null,
    val createdAt: String? = null,
    val emailVerifiedAt: String? = null,
    val doctorVerifiedAt: String? = null
)
data class ReviewInput(val reason: String)

interface MediPassApi {
    @GET("api/auth/csrf")
    suspend fun csrf(): CsrfResponse

    @FormUrlEncoded
    @POST("api/auth/login")
    suspend fun login(
        @Field("username") email: String,
        @Field("password") password: String,
        @Header("X-XSRF-TOKEN") csrf: String
    ): LoginResponse

    @GET("api/auth/me")
    suspend fun currentUser(): CurrentUser

    @POST("api/auth/logout")
    suspend fun logout(@Header("X-XSRF-TOKEN") csrf: String)

    @Multipart
    @POST("api/auth/register")
    suspend fun register(
        @Header("X-XSRF-TOKEN") csrf: String,
        @PartMap fields: Map<String, @JvmSuppressWildcards RequestBody>,
        @Part licenseDocument: MultipartBody.Part? = null
    ): MessageResponse

    @POST("api/auth/register/verify")
    suspend fun verifyRegistration(@Header("X-XSRF-TOKEN") csrf: String, @Body input: OtpInput): MessageResponse

    @POST("api/auth/register/resend")
    suspend fun resendRegistration(@Header("X-XSRF-TOKEN") csrf: String, @Body input: Map<String, String>): MessageResponse

    @POST("api/auth/password/reset/start")
    suspend fun startPasswordReset(@Header("X-XSRF-TOKEN") csrf: String, @Body input: Map<String, String>): MessageResponse

    @POST("api/auth/password/reset/complete")
    suspend fun completePasswordReset(@Header("X-XSRF-TOKEN") csrf: String, @Body input: PasswordResetInput): MessageResponse

    @POST("api/auth/account/closure-request")
    suspend fun requestAccountClosure(@Header("X-XSRF-TOKEN") csrf: String): MessageResponse

    @GET("api/account/export")
    @Streaming
    suspend fun exportAccount(): Response<ResponseBody>

    @POST("api/account/consent/withdraw")
    suspend fun withdrawConsent(@Header("X-XSRF-TOKEN") csrf: String): MessageResponse

    @POST("api/account/consent/accept")
    suspend fun acceptConsent(@Header("X-XSRF-TOKEN") csrf: String): MessageResponse

    @DELETE("api/account")
    suspend fun permanentlyDeleteAccount(@Header("X-XSRF-TOKEN") csrf: String)

    @POST("api/devices/register")
    suspend fun registerDevice(@Header("X-XSRF-TOKEN") csrf: String, @Body input: DeviceRegistrationInput)

    @POST("api/devices/signals")
    suspend fun reportDeviceSignals(@Header("X-XSRF-TOKEN") csrf: String, @Body input: DeviceSignals)

    @POST("api/devices/push-token")
    suspend fun registerPushToken(@Header("X-XSRF-TOKEN") csrf: String, @Body input: PushTokenInput)

    @POST("api/devices/push-token/remove")
    suspend fun removePushToken(@Header("X-XSRF-TOKEN") csrf: String, @Body input: Map<String, String>)

    @GET("api/records")
    suspend fun records(): List<ApiRecord>

    @POST("api/records")
    suspend fun createRecord(@Header("X-XSRF-TOKEN") csrf: String, @Body record: RecordInput): ApiRecord

    @PUT("api/records/{id}")
    suspend fun updateRecord(
        @Header("X-XSRF-TOKEN") csrf: String,
        @Path("id") id: String,
        @Body record: RecordUpdateInput
    ): ApiRecord

    @POST("api/prescriptions")
    suspend fun createPrescription(
        @Header("X-XSRF-TOKEN") csrf: String,
        @Body prescription: PrescriptionInput
    ): ApiRecord

    @POST("api/lab-results")
    suspend fun createLabResult(
        @Header("X-XSRF-TOKEN") csrf: String,
        @Body result: LabResultInput
    ): ApiRecord

    @GET("api/activity")
    suspend fun activity(): List<AccessEvent>

    @GET("api/profile")
    suspend fun profile(): PatientProfile

    @PUT("api/profile")
    suspend fun saveProfile(@Header("X-XSRF-TOKEN") csrf: String, @Body profile: ProfileInput): PatientProfile

    @GET("api/documents")
    suspend fun documents(): List<HealthDocument>

    @Streaming
    @GET("api/documents/{id}/content")
    suspend fun patientDocumentContent(@Path("id") id: String): Response<ResponseBody>

    @Multipart
    @POST("api/documents")
    suspend fun uploadDocument(
        @Header("X-XSRF-TOKEN") csrf: String,
        @Part("title") title: RequestBody,
        @Part("type") type: RequestBody,
        @Part("clientId") clientId: RequestBody,
        @Part("visitDate") visitDate: RequestBody,
        @Part("facilityName") facilityName: RequestBody,
        @Part("diagnosis") diagnosis: RequestBody,
        @Part file: MultipartBody.Part
    ): HealthDocument

    @GET("api/shares/{shareId}/documents")
    suspend fun sharedDocuments(@Path("shareId") shareId: String): List<HealthDocument>

    @Streaming
    @GET("api/shares/{shareId}/documents/{documentId}/content")
    suspend fun sharedDocumentContent(
        @Path("shareId") shareId: String,
        @Path("documentId") documentId: String
    ): Response<ResponseBody>

    @GET("api/shares/{shareId}/profile")
    suspend fun sharedProfile(@Path("shareId") shareId: String): PatientProfile

    @GET("api/reminders")
    suspend fun reminders(): List<Reminder>

    @POST("api/reminders")
    suspend fun createReminder(@Header("X-XSRF-TOKEN") csrf: String, @Body reminder: ReminderInput): Reminder

    @DELETE("api/reminders/{id}")
    suspend fun deleteReminder(@Header("X-XSRF-TOKEN") csrf: String, @Path("id") id: String)

    @GET("api/dose-logs")
    suspend fun doseLogs(@retrofit2.http.Query("date") date: String): List<DoseLog>

    @GET("api/dose-logs/adherence")
    suspend fun doseAdherence(
        @retrofit2.http.Query("days") days: Int,
        @retrofit2.http.Query("zone") zone: String
    ): AdherenceSummary

    @POST("api/dose-logs/{id}/taken")
    suspend fun markDoseTaken(@Header("X-XSRF-TOKEN") csrf: String, @Path("id") id: String): DoseLog

    @POST("api/dose-logs/{id}/skip")
    suspend fun skipDose(@Header("X-XSRF-TOKEN") csrf: String, @Path("id") id: String): DoseLog

    @POST("api/dose-logs/{id}/snooze")
    suspend fun snoozeDose(
        @Header("X-XSRF-TOKEN") csrf: String,
        @Path("id") id: String,
        @Body input: SnoozeInput
    ): DoseLog

    @GET("api/appointments")
    suspend fun appointments(): List<Appointment>

    @POST("api/appointments")
    suspend fun createAppointment(
        @Header("X-XSRF-TOKEN") csrf: String,
        @Body appointment: AppointmentInput
    ): Appointment

    @PUT("api/appointments/{id}/status")
    suspend fun updateAppointmentStatus(
        @Header("X-XSRF-TOKEN") csrf: String,
        @Path("id") id: String,
        @Body input: AppointmentStatusInput
    ): Appointment

    @DELETE("api/appointments/{id}")
    suspend fun deleteAppointment(@Header("X-XSRF-TOKEN") csrf: String, @Path("id") id: String)

    @GET("api/contributions")
    suspend fun contributions(): List<DoctorContribution>

    @GET("api/contributions/doctor")
    suspend fun doctorContributions(): List<DoctorContribution>

    @GET("api/family")
    suspend fun familyMembers(): List<FamilyMember>

    @POST("api/family")
    suspend fun createFamilyMember(
        @Header("X-XSRF-TOKEN") csrf: String,
        @Body member: FamilyMemberInput
    ): FamilyMember

    @DELETE("api/family/{id}")
    suspend fun deleteFamilyMember(@Header("X-XSRF-TOKEN") csrf: String, @Path("id") id: String)

    @GET("api/fhir/patient")
    suspend fun fhirExport(): Response<ResponseBody>

    @POST("api/shares/{shareId}/contributions")
    suspend fun createContribution(
        @Header("X-XSRF-TOKEN") csrf: String,
        @Path("shareId") shareId: String,
        @Body contribution: ContributionInput
    ): DoctorContribution

    @POST("api/contributions/{id}/approve")
    suspend fun approveContribution(@Header("X-XSRF-TOKEN") csrf: String, @Path("id") id: String)

    @POST("api/contributions/{id}/reject")
    suspend fun rejectContribution(@Header("X-XSRF-TOKEN") csrf: String, @Path("id") id: String)

    @POST("api/shares")
    suspend fun createShare(@Header("X-XSRF-TOKEN") csrf: String, @Body share: ShareInput): ShareResponse

    @POST("api/shares/{id}/regenerate-qr")
    suspend fun regenerateQr(@Header("X-XSRF-TOKEN") csrf: String, @Path("id") id: String): ShareResponse

    @POST("api/shares/scan")
    suspend fun scanShare(@Header("X-XSRF-TOKEN") csrf: String, @Body token: Map<String, String>): ScanResponse

    @GET("api/shares")
    suspend fun patientShares(): List<ShareSession>

    @GET("api/shares/doctor")
    suspend fun doctorShares(@retrofit2.http.Query("includeHistory") includeHistory: Boolean = false): List<ShareSession>

    @GET("api/shares/{id}/status")
    suspend fun shareStatus(@Path("id") id: String): ShareSession

    @POST("api/shares/{id}/approve")
    suspend fun approveShare(@Header("X-XSRF-TOKEN") csrf: String, @Path("id") id: String): ShareSession

    @POST("api/shares/{id}/deny")
    suspend fun denyShare(
        @Header("X-XSRF-TOKEN") csrf: String,
        @Path("id") id: String,
        @Body body: ReasonInput = ReasonInput()
    )

    @POST("api/shares/{id}/revoke")
    suspend fun revokeShare(
        @Header("X-XSRF-TOKEN") csrf: String,
        @Path("id") id: String,
        @Body body: ReasonInput = ReasonInput()
    )

    @POST("api/shares/revoke-all")
    suspend fun revokeAllShares(
        @Header("X-XSRF-TOKEN") csrf: String,
        @Body body: ReasonInput = ReasonInput()
    ): RevokeAllResponse

    @POST("api/shares/{id}/extension-request")
    suspend fun requestShareExtension(
        @Header("X-XSRF-TOKEN") csrf: String,
        @Path("id") id: String,
        @Body input: ExtensionInput
    ): ShareSession

    @POST("api/shares/{id}/extension/approve")
    suspend fun approveShareExtension(@Header("X-XSRF-TOKEN") csrf: String, @Path("id") id: String): ShareSession

    @POST("api/shares/{id}/extension/deny")
    suspend fun denyShareExtension(@Header("X-XSRF-TOKEN") csrf: String, @Path("id") id: String): ShareSession

    @GET("api/shares/{id}/records")
    suspend fun sharedRecords(@Path("id") id: String): List<ApiRecord>

    @GET("api/shares/{id}/bundle")
    suspend fun sharedBundle(@Path("id") id: String): SharedBundleResponse

    @GET("api/admin/audit")
    suspend fun verifyAudit(): AuditIntegrity

    @GET("api/admin/security-alerts")
    suspend fun securityAlerts(): List<SecurityAlert>

    @POST("api/admin/security-alerts/{id}/acknowledge")
    suspend fun acknowledgeSecurityAlert(@Header("X-XSRF-TOKEN") csrf: String, @Path("id") id: Long)

    @GET("api/admin/accounts")
    suspend fun adminAccounts(): List<AccountSummary>

    @Streaming
    @GET("api/admin/accounts/{id}/license-document")
    suspend fun licenseDocument(@Path("id") id: Long): Response<ResponseBody>

    @POST("api/admin/accounts/{id}/doctor/approve")
    suspend fun approveDoctor(@Header("X-XSRF-TOKEN") csrf: String, @Path("id") id: Long): AccountSummary

    @POST("api/admin/accounts/{id}/doctor/reject")
    suspend fun rejectDoctor(@Header("X-XSRF-TOKEN") csrf: String, @Path("id") id: Long, @Body input: ReviewInput): AccountSummary

    @POST("api/admin/accounts/{id}/suspend")
    suspend fun suspendAccount(@Header("X-XSRF-TOKEN") csrf: String, @Path("id") id: Long, @Body input: ReviewInput): AccountSummary

    @POST("api/admin/accounts/{id}/reactivate")
    suspend fun reactivateAccount(@Header("X-XSRF-TOKEN") csrf: String, @Path("id") id: Long): AccountSummary

    @POST("api/admin/accounts/{id}/close")
    suspend fun closeAccount(@Header("X-XSRF-TOKEN") csrf: String, @Path("id") id: Long): AccountSummary

    companion object {
        @Volatile
        private var sessionCookies: PersistentCookieJar? = null

        fun create(context: Context, deviceIdentity: DeviceIdentity): MediPassApi {
            val jar = sessionCookies ?: synchronized(this) {
                sessionCookies ?: PersistentCookieJar(context.applicationContext).also { sessionCookies = it }
            }
            val client = OkHttpClient.Builder()
                .cookieJar(jar)
                .addInterceptor(Interceptor { chain ->
                    val request = chain.request()
                    val builder = request.newBuilder()
                    deviceIdentity.sign(request).forEach { (name, value) -> builder.header(name, value) }
                    chain.proceed(builder.build())
                })
                .build()
            return Retrofit.Builder()
                .baseUrl(BuildConfig.API_BASE_URL)
                .client(client)
                .addConverterFactory(GsonConverterFactory.create())
                .build()
                .create(MediPassApi::class.java)
        }
    }

    fun clearLocalSession() {
        sessionCookies?.clear()
    }
}
