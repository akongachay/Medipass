package vn.medipass.android

import android.app.Application
import androidx.room.Room
import net.sqlcipher.database.SQLiteDatabase
import net.sqlcipher.database.SupportFactory
import vn.medipass.android.data.MediPassDatabase
import vn.medipass.android.api.MediPassApi
import vn.medipass.android.api.DeviceIdentity
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

class MediPassApplication : Application() {
    val deviceIdentity: DeviceIdentity by lazy { DeviceIdentity(applicationContext) }
    val api: MediPassApi by lazy { MediPassApi.create(applicationContext, deviceIdentity) }
    lateinit var vault: LocalVault
        private set
    lateinit var database: MediPassDatabase
        private set

    override fun onCreate() {
        super.onCreate()
        SQLiteDatabase.loadLibs(this)
        vault = LocalVault(this)
        database = buildDatabase()
    }

    fun eraseLocalHealthData() {
        database.close()
        check(deleteDatabase("medipass.db")) { "Could not remove the encrypted local database." }
        vault.clear()
        database = buildDatabase()
    }

    private fun buildDatabase(): MediPassDatabase =
        Room.databaseBuilder(this, MediPassDatabase::class.java, "medipass.db")
            .openHelperFactory(SupportFactory(vault.databasePassphrase(), null, true))
            .addMigrations(MIGRATION_1_2)
            .addMigrations(MIGRATION_2_3)
            .addMigrations(MIGRATION_3_4)
            .build()

    companion object {
        private val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL("ALTER TABLE health_records ADD COLUMN serverDocumentId TEXT")
            }
        }

        private val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL("ALTER TABLE health_records ADD COLUMN visitDate TEXT")
                database.execSQL("ALTER TABLE health_records ADD COLUMN facilityName TEXT")
                database.execSQL("ALTER TABLE health_records ADD COLUMN diagnosis TEXT")
            }
        }

        private val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL("ALTER TABLE health_records ADD COLUMN owner TEXT NOT NULL DEFAULT ''")
            }
        }
    }
}
