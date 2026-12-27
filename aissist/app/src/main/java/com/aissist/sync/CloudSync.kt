package com.aissist.sync

import android.app.Activity
import android.content.Context
import android.util.Log
import com.aissist.data.AppDatabase
import com.aissist.data.Instruction
import com.aissist.data.Interest
import com.aissist.data.ItemEntity
import com.aissist.data.PendingSync
import com.aissist.data.RecordType
import com.aissist.data.RunEntity
import com.aissist.data.SettingsStore
import com.aissist.data.TasteProfileVersion
import com.aissist.data.UserProfile
import com.aissist.engine.AppJson
import com.google.firebase.FirebaseApp
import com.google.firebase.Timestamp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.GoogleAuthProvider
import com.google.firebase.firestore.Blob
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreSettings
import com.google.firebase.firestore.MemoryCacheSettings
import com.google.firebase.firestore.Query
import com.google.firebase.firestore.Source
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive
import javax.crypto.AEADBadTagException

data class SyncAccount(val uid: String, val email: String?)

data class SyncReport(val pulled: Int, val pushed: Int, val unreadable: Int)

class SyncKeyChangedException :
    IllegalStateException("The sync passphrase was changed or erased on another device. Turn sync off and on again.")

/**
 * End-to-end encrypted sync through Firestore.
 *
 * Cloud layout (all of it unreadable without the passphrase):
 *   users/{uid}                 kdf, iter, salt, wrapped (the data key, wrapped), kid, v
 *   users/{uid}/records/{hmac}  c = nonce‖AES-GCM(envelope JSON), t = server time, v
 *
 * Google can see: the account, how many records there are, their sizes and when they change.
 * It can't see what any record is or says.
 */
class CloudSync(
    private val context: Context,
    private val db: AppDatabase,
    private val settings: SettingsStore,
    private val onProfileChanged: suspend (UserProfile) -> Unit = {},
) {
    private val lock = Mutex()

    /** Cloud sync needs a google-services.json in the build (see the README). */
    val available: Boolean by lazy { FirebaseApp.getApps(context).isNotEmpty() && webClientId() != null }

    private fun webClientId(): String? {
        val id = context.resources.getIdentifier("default_web_client_id", "string", context.packageName)
        return if (id == 0) null else context.getString(id).takeIf { it.isNotBlank() }
    }

    private val auth: FirebaseAuth get() = FirebaseAuth.getInstance()

    private val firestore: FirebaseFirestore by lazy {
        FirebaseFirestore.getInstance().also { fs ->
            runCatching {
                // Nothing is kept by Firestore on the phone: the local database is the copy.
                fs.firestoreSettings = FirebaseFirestoreSettings.Builder()
                    .setLocalCacheSettings(MemoryCacheSettings.newBuilder().build())
                    .build()
            }
        }
    }

    private fun userDoc(uid: String) = firestore.collection("users").document(uid)
    private fun records(uid: String) = userDoc(uid).collection("records")

    fun account(): SyncAccount? = if (!available) null else auth.currentUser?.let { SyncAccount(it.uid, it.email) }

    // ------------------------------------------------------------------ setting up

    suspend fun signIn(activity: Activity): SyncAccount {
        check(available) { "Cloud sync isn't set up in this build" }
        val token = GoogleSignIn.idToken(activity, webClientId()!!)
        val user = auth.signInWithCredential(GoogleAuthProvider.getCredential(token, null)).await().user
            ?: error("Google sign-in failed")
        return SyncAccount(user.uid, user.email)
    }

    /** True if a sync passphrase was already chosen (on this or another device). */
    suspend fun hasCloudKey(): Boolean {
        val acct = account() ?: error("Sign in first")
        return userDoc(acct.uid).get(Source.SERVER).await().getBlob("wrapped") != null
    }

    /** First device: makes a new data key and stores it in the cloud, wrapped by [passphrase]. */
    suspend fun createKey(passphrase: String) {
        val acct = account() ?: error("Sign in first")
        require(passphrase.length >= 8) { "Use at least 8 characters" }
        val dataKey = SyncCrypto.randomBytes(32)
        val salt = SyncCrypto.randomBytes(16)
        val iterations = SyncCrypto.DEFAULT_ITERATIONS
        val wrapped = withContext(Dispatchers.Default) {
            val kek = SyncCrypto.deriveKek(passphrase.toCharArray(), salt, iterations)
            SyncCrypto.seal(kek, dataKey, SyncCrypto.wrapAad(acct.uid))
        }
        val ref = userDoc(acct.uid)
        firestore.runTransaction { tx ->
            if (tx.get(ref).getBlob("wrapped") != null) {
                throw IllegalStateException("A sync passphrase already exists for this account. Enter it instead.")
            }
            tx.set(
                ref,
                mapOf(
                    "kdf" to "pbkdf2-hmac-sha256",
                    "iter" to iterations.toLong(),
                    "salt" to Blob.fromBytes(salt),
                    "wrapped" to Blob.fromBytes(wrapped),
                    "kid" to keyId(dataKey),
                    "v" to 1L,
                    "created" to FieldValue.serverTimestamp(),
                ),
            )
            null
        }.await()
        settings.setSync(acct.uid, acct.email, dataKey)
        markEverythingDirty()
    }

    /** Another device: unwraps the data key with [passphrase]. */
    suspend fun unlock(passphrase: String) {
        val acct = account() ?: error("Sign in first")
        val doc = userDoc(acct.uid).get(Source.SERVER).await()
        val wrapped = doc.getBlob("wrapped")?.toBytes() ?: error("No sync passphrase exists yet; create one")
        val salt = doc.getBlob("salt")?.toBytes() ?: error("The cloud key is damaged")
        val iterations = (doc.getLong("iter") ?: SyncCrypto.DEFAULT_ITERATIONS.toLong()).toInt()
        val dataKey = withContext(Dispatchers.Default) {
            val kek = SyncCrypto.deriveKek(passphrase.toCharArray(), salt, iterations)
            try {
                SyncCrypto.open(kek, wrapped, SyncCrypto.wrapAad(acct.uid))
            } catch (e: AEADBadTagException) {
                throw IllegalArgumentException("That passphrase is not right")
            }
        }
        settings.setSync(acct.uid, acct.email, dataKey)
        markEverythingDirty()
    }

    /** Stops syncing on this device. Local data stays; the cloud copy stays for other devices. */
    suspend fun turnOff() {
        settings.setSync(null, null, null)
        if (available) auth.signOut()
    }

    /** Deletes the whole cloud copy (for a forgotten passphrase). Local data stays. */
    suspend fun eraseCloud() {
        val acct = account() ?: error("Sign in first")
        lock.withLock {
            while (true) {
                val page = records(acct.uid).limit(400).get(Source.SERVER).await()
                if (page.isEmpty) break
                val batch = firestore.batch()
                page.documents.forEach { batch.delete(it.reference) }
                batch.commit().await()
            }
            userDoc(acct.uid).delete().await()
        }
        settings.setSync(null, null, null)
        auth.signOut()
    }

    private fun keyId(dataKey: ByteArray) = SyncCrypto.hex(SyncCrypto.hmac(dataKey, "aissist/kid/v1".toByteArray())).take(16)

    /** Queues every local record for upload (after turning sync on, so the cloud gets it all). */
    private suspend fun markEverythingDirty() {
        val keys = buildList {
            if (db.profile().get() != null) add("${RecordType.PROFILE}/${UserProfile.ME}")
            db.interests().list().forEach { add("${RecordType.INTEREST}/${it.id}") }
            db.instructions().list().forEach { add("${RecordType.REQUEST}/${it.id}") }
            db.taste().ids().forEach { add("${RecordType.TASTE}/$it") }
            db.runs().ids().forEach { add("${RecordType.RUN}/$it") }
            db.items().ids().forEach { add("${RecordType.ITEM}/$it") }
            if (settings.current().hasApiKey) add("${RecordType.SECRET}/openrouter")
        }
        val now = System.currentTimeMillis()
        db.pending().markAll(keys.map { PendingSync(it, now) })
    }

    // ------------------------------------------------------------------ syncing

    /** Pulls what other devices changed, then pushes local changes. */
    suspend fun syncNow(): SyncReport = lock.withLock {
        val s = settings.current()
        val uid = s.syncUid ?: error("Cloud sync is off")
        val dataKey = settings.syncKey() ?: error("Cloud sync is off")
        try {
            check(available) { "Cloud sync isn't set up in this build" }
            val user = auth.currentUser
            if (user == null || user.uid != uid) error("Signed out of Google. Turn sync on again in Settings.")
            val envelope = userDoc(uid).get(Source.SERVER).await()
            if (envelope.getString("kid") != keyId(dataKey)) throw SyncKeyChangedException()
            val keys = SyncKeys(dataKey)
            val (pulled, unreadable) = pull(uid, keys)
            val pushed = push(uid, keys)
            settings.setSyncResult(System.currentTimeMillis(), if (unreadable > 0) "$unreadable records couldn't be read" else null)
            SyncReport(pulled, pushed, unreadable)
        } catch (e: Exception) {
            Log.w(TAG, "sync failed", e)
            settings.setSyncResult(System.currentTimeMillis(), e.message ?: e.javaClass.simpleName)
            throw e
        }
    }

    private suspend fun pull(uid: String, keys: SyncKeys): Pair<Int, Int> {
        val s = settings.current()
        // A little overlap: a write can become visible with a slightly earlier server time.
        val sinceSec = (s.lastPullSeconds - 60).coerceAtLeast(0)
        var query: Query = records(uid).whereGreaterThan("t", Timestamp(sinceSec, 0)).orderBy("t").limit(PAGE.toLong())
        var applied = 0
        var unreadable = 0
        var newest: Timestamp? = null
        var last: DocumentSnapshot? = null
        while (true) {
            val page = (last?.let { query.startAfter(it) } ?: query).get(Source.SERVER).await()
            for (doc in page.documents) {
                val t = doc.getTimestamp("t") ?: continue
                if (newest == null || t > newest) newest = t
                val bytes = doc.getBlob("c")?.toBytes() ?: continue
                val env = try {
                    AppJson.decodeFromString(Envelope.serializer(), keys.decrypt(doc.id, bytes).decodeToString())
                } catch (e: Exception) {
                    unreadable++
                    continue
                }
                if (keys.docId(env.k) != doc.id) { unreadable++; continue }
                try {
                    apply(env)
                    applied++
                } catch (e: Exception) {
                    Log.w(TAG, "couldn't apply ${env.k.substringBefore('/')}", e)
                    unreadable++
                }
            }
            if (page.size() < PAGE) break
            last = page.documents.last()
        }
        newest?.let { settings.setLastPull(it.seconds, it.nanoseconds) }
        return applied to unreadable
    }

    private suspend fun push(uid: String, keys: SyncKeys): Int {
        var pushed = 0
        repeat(MAX_PUSH_ROUNDS) {
            val marks = db.pending().batch(BATCH)
            if (marks.isEmpty()) return pushed
            val batch = firestore.batch()
            var any = false
            for (m in marks) {
                val env = localRecord(m) ?: continue
                val docId = keys.docId(env.k)
                val plain = AppJson.encodeToString(Envelope.serializer(), env).encodeToByteArray()
                batch.set(
                    records(uid).document(docId),
                    mapOf("c" to Blob.fromBytes(keys.encrypt(docId, plain)), "t" to FieldValue.serverTimestamp(), "v" to 1L),
                )
                any = true
            }
            if (any) batch.commit().await()
            marks.forEach { db.pending().clear(it.key, it.at) }
            pushed += marks.size
        }
        return pushed
    }

    // ------------------------------------------------------------------ records

    private fun <T> encode(serializer: KSerializer<T>, value: T): JsonElement = AppJson.encodeToJsonElement(serializer, value)
    private fun <T> decode(serializer: KSerializer<T>, env: Envelope): T = AppJson.decodeFromJsonElement(serializer, env.v!!)

    /** The current local state of a marked record, or a tombstone if it was deleted. */
    private suspend fun localRecord(m: PendingSync): Envelope? {
        val type = m.key.substringBefore('/')
        val id = m.key.substringAfter('/')
        fun gone() = Envelope(m.key, m.at, d = true) // deleted at the time it was marked
        return when (type) {
            RecordType.PROFILE -> db.profile().get()?.let { Envelope(m.key, it.updatedAt, v = encode(UserProfile.serializer(), it)) }
            RecordType.INTEREST -> db.interests().get(id)?.let { Envelope(m.key, it.updatedAt, v = encode(Interest.serializer(), it)) } ?: gone()
            RecordType.REQUEST -> db.instructions().get(id)?.let { Envelope(m.key, it.updatedAt, v = encode(Instruction.serializer(), it)) } ?: gone()
            RecordType.ITEM -> db.items().get(id)?.let { Envelope(m.key, it.updatedAt, v = encode(ItemEntity.serializer(), it)) }
            RecordType.RUN -> db.runs().get(id)?.let { Envelope(m.key, it.updatedAt, v = encode(RunEntity.serializer(), it)) }
            RecordType.TASTE -> db.taste().get(id)?.let { Envelope(m.key, it.createdAt, v = encode(TasteProfileVersion.serializer(), it)) }
            RecordType.SECRET -> {
                val s = settings.current()
                val key = settings.apiKey()
                if (key == null) Envelope(m.key, s.apiKeyUpdatedAt, d = true)
                else Envelope(m.key, s.apiKeyUpdatedAt, v = JsonObject(mapOf("key" to JsonPrimitive(key))))
            }
            else -> null
        }
    }

    /** Marks a record to be pushed again (this device has a newer copy than the cloud). */
    private suspend fun repush(key: String) = db.pending().mark(PendingSync(key, System.currentTimeMillis()))

    /**
     * Applies a record from the cloud. Writes go straight to the database (not through RoomStore),
     * so they aren't uploaded again, unless this device's copy turns out newer.
     */
    private suspend fun apply(env: Envelope) {
        val type = env.k.substringBefore('/')
        val id = env.k.substringAfter('/')
        val pending = db.pending().get(env.k)
        when (type) {
            RecordType.PROFILE -> {
                if (env.d) return
                val remote = decode(UserProfile.serializer(), env)
                val local = db.profile().get()
                when (lww(local?.updatedAt, remote.updatedAt)) {
                    Winner.REMOTE -> { db.profile().upsert(remote); onProfileChanged(remote) }
                    Winner.LOCAL -> repush(env.k)
                    Winner.SAME -> {}
                }
            }
            RecordType.INTEREST -> applySimple(
                env, pending, db.interests().get(id)?.updatedAt,
                upsert = { db.interests().upsert(decode(Interest.serializer(), env)) },
                delete = { db.interests().delete(id) },
            )
            RecordType.REQUEST -> applySimple(
                env, pending, db.instructions().get(id)?.updatedAt,
                upsert = { db.instructions().upsert(decode(Instruction.serializer(), env)) },
                delete = { db.instructions().delete(id) },
            )
            RecordType.RUN -> applySimple(
                env, pending, db.runs().get(id)?.updatedAt,
                upsert = { db.runs().upsert(decode(RunEntity.serializer(), env)) },
                delete = {},
            )
            RecordType.TASTE -> if (!env.d && db.taste().get(id) == null) db.taste().upsert(decode(TasteProfileVersion.serializer(), env))
            RecordType.ITEM -> {
                if (env.d) return
                val remote = decode(ItemEntity.serializer(), env)
                val local = db.items().get(id)
                if (local == null) {
                    db.items().upsert(remote)
                } else {
                    val merged = mergeItems(local, remote)
                    if (merged != local) db.items().upsert(merged)
                    if (merged != remote) repush(env.k)
                }
            }
            RecordType.SECRET -> {
                val localAt = settings.current().apiKeyUpdatedAt
                when {
                    env.u > localAt -> {
                        val key = if (env.d) null else (env.v as? JsonObject)?.get("key")?.jsonPrimitive?.content
                        settings.setApiKey(key, env.u)
                    }
                    env.u < localAt -> repush(env.k)
                }
            }
        }
    }

    private suspend fun applySimple(
        env: Envelope,
        pending: PendingSync?,
        localUpdatedAt: Long?,
        upsert: suspend () -> Unit,
        delete: suspend () -> Unit,
    ) {
        if (localUpdatedAt == null) {
            // Deleted here and not uploaded yet: keep it deleted unless the cloud copy is newer.
            if (pending != null && pending.at >= env.u) return
            if (!env.d) upsert()
            return
        }
        when (lww(localUpdatedAt, env.u)) {
            Winner.REMOTE -> if (env.d) delete() else upsert()
            Winner.LOCAL -> repush(env.k)
            Winner.SAME -> {}
        }
    }

    companion object {
        private const val TAG = "CloudSync"
        private const val PAGE = 300
        private const val BATCH = 200
        private const val MAX_PUSH_ROUNDS = 100
    }
}

enum class Winner { LOCAL, REMOTE, SAME }

/** Last writer wins, by the time each side last changed the record. */
fun lww(localUpdatedAt: Long?, remoteUpdatedAt: Long): Winner = when {
    localUpdatedAt == null || remoteUpdatedAt > localUpdatedAt -> Winner.REMOTE
    localUpdatedAt > remoteUpdatedAt -> Winner.LOCAL
    else -> Winner.SAME
}
