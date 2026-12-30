package app.milewage.data.db

import android.content.Context
import androidx.room3.Database
import androidx.room3.Room
import androidx.room3.RoomDatabase
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteDriver
import androidx.sqlite.SQLiteStatement
import androidx.sqlite.driver.AndroidSQLiteDriver

@Database(
    entities = [
        VehicleEntity::class,
        ShiftEntity::class,
        TripEntity::class,
        OdometerEntity::class,
        FixEntity::class,
        InterruptionEntity::class,
        MovementEntity::class,
        MovementFixEntity::class,
        KvEntity::class,
    ],
    version = StandaloneDatabase.VERSION,
    exportSchema = true,
)
abstract class StandaloneDatabase : RoomDatabase() {
    abstract fun dao(): StoreDao

    companion object {
        const val FILE_NAME = "milewage_standalone.db"
        const val VERSION = 1

        fun open(context: Context): StandaloneDatabase =
            Room.databaseBuilder<StandaloneDatabase>(context.applicationContext, FILE_NAME)
                .setDriver(DurableDriver(AndroidSQLiteDriver()))
                .setJournalMode(JournalMode.WRITE_AHEAD_LOGGING)
                .build()
    }
}

/** Ensures `foreign_keys = ON` and `synchronous = FULL` across power loss mid-shift. */
class DurableDriver(private val delegate: SQLiteDriver) : SQLiteDriver {
    override val hasConnectionPool: Boolean get() = delegate.hasConnectionPool

    override fun open(fileName: String): SQLiteConnection {
        val c = Durable(delegate.open(fileName))
        c.exec("PRAGMA foreign_keys = ON")
        c.exec("PRAGMA synchronous = FULL")
        return c
    }

    private class Durable(private val c: SQLiteConnection) : SQLiteConnection {
        override fun inTransaction(): Boolean = c.inTransaction()

        override fun prepare(sql: String): SQLiteStatement {
            val s = sql.trim().replace(Regex("\\s+"), " ")
            return c.prepare(if (s.equals("PRAGMA synchronous = NORMAL", ignoreCase = true)) "PRAGMA synchronous = FULL" else sql)
        }

        override fun close() = c.close()

        fun exec(sql: String) {
            val st = c.prepare(sql)
            try {
                st.step()
            } finally {
                st.close()
            }
        }
    }
}
