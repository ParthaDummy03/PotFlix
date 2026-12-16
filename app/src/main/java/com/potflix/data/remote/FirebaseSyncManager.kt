package com.potflix.data.remote

import android.util.Log
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.SetOptions
import com.potflix.data.local.entity.LocalMovieEntity
import com.potflix.domain.model.Movie
import java.security.MessageDigest
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.tasks.await
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class FirebaseSyncManager @Inject constructor() {
    private val auth = FirebaseAuth.getInstance()
    private val firestore = FirebaseFirestore.getInstance()

    suspend fun initAuth() {
        if (auth.currentUser == null) {
            try {
                auth.signInAnonymously().await()
                Log.d("FirebaseSyncManager", "Signed in anonymously: ${auth.currentUser?.uid}")
            } catch (e: Exception) {
                Log.e("FirebaseSyncManager", "Anonymous auth failed", e)
            }
        }
    }

    suspend fun signUp(email: String, password: String): Result<Unit> {
        return try {
            val currentUser = auth.currentUser
            if (currentUser != null && currentUser.isAnonymous) {
                val credential = com.google.firebase.auth.EmailAuthProvider.getCredential(email, password)
                currentUser.linkWithCredential(credential).await()
            } else {
                auth.createUserWithEmailAndPassword(email, password).await()
            }
            Result.success(Unit)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun login(email: String, password: String): Result<Unit> {
        return try {
            auth.signInWithEmailAndPassword(email, password).await()
            Result.success(Unit)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun logout() {
        auth.signOut()
        initAuth()
    }

    val currentUserEmail: kotlinx.coroutines.flow.Flow<String?> = callbackFlow {
        val listener = FirebaseAuth.AuthStateListener { firebaseAuth ->
            val user = firebaseAuth.currentUser
            if (user != null && !user.isAnonymous) {
                trySend(user.email)
            } else {
                trySend(null)
            }
        }
        auth.addAuthStateListener(listener)
        awaitClose { auth.removeAuthStateListener(listener) }
    }

    private fun getUserId(): String? = auth.currentUser?.uid

    private fun stableDocumentId(url: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(url.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }

    private fun writeItems(collectionName: String, items: List<Pair<String, Map<String, Any?>>>) {
        val uid = getUserId() ?: return
        val collection = firestore.collection("users").document(uid)
            .collection("data").document(collectionName).collection("items")

        // Firestore batches are limited to 500 writes. Keep a safety margin.
        items.distinctBy { it.first }.chunked(450).forEach { chunk ->
            val batch = firestore.batch()
            chunk.forEach { (documentId, data) ->
                batch.set(collection.document(documentId), data, SetOptions.merge())
            }
            batch.commit().addOnFailureListener { e ->
                Log.e("FirebaseSyncManager", "Failed to sync $collectionName batch", e)
            }
        }
    }

    fun syncWatchHistory(history: List<Movie>) {
        val items = history.map { movie ->
            stableDocumentId(movie.url) to mapOf(
                "title" to movie.title,
                "url" to movie.url,
                "poster" to movie.poster,
                "playbackPosition" to movie.playbackPosition,
                "duration" to movie.duration,
                "lastPlayedStreamUrl" to movie.lastPlayedStreamUrl,
                "isWatched" to movie.isWatched
            )
        }
        writeItems("history", items)
    }

    fun syncWatchlist(watchlist: List<LocalMovieEntity>) {
        val items = watchlist.map { movie ->
            stableDocumentId(movie.url) to mapOf(
                "title" to movie.title,
                "url" to movie.url,
                "poster" to movie.poster,
                "timestamp" to movie.timestamp
            )
        }
        writeItems("watchlist", items)
    }
}
