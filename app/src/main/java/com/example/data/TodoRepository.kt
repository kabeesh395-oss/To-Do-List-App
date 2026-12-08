package com.example.data

import android.content.Context
import com.example.R
import com.example.model.MAX_TODO_TITLE_LENGTH
import com.example.model.Todo
import com.google.firebase.Firebase
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.auth
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.Query
import com.google.firebase.firestore.snapshots
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.tasks.await

interface TodoRepository {
    fun observeTodos(userId: String): Flow<List<Todo>>
    suspend fun addTodo(userId: String, title: String, done: Boolean = false): Result<Unit>
    suspend fun toggleTodo(userId: String, todoId: String, done: Boolean): Result<Unit>
    suspend fun deleteTodo(userId: String, todoId: String): Result<Unit>
    suspend fun clearCompleted(userId: String, completedTodoIds: List<String>): Result<Unit>
}

class FirestoreTodoRepository(
    private val db: FirebaseFirestore,
    private val auth: FirebaseAuth = Firebase.auth,
) : TodoRepository {

    constructor(context: Context) : this(
        db = FirebaseFirestore.getInstance(
            context.applicationContext.getString(R.string.firestore_database_id)
        )
    )

    private fun requireAuthenticatedUserId(expectedUserId: String): String {
        val uid = auth.currentUser?.uid
            ?: throw IllegalStateException("User must be signed in with Google before accessing Firestore.")
        check(uid == expectedUserId) {
            "Signed-in user changed; refusing cross-user operation."
        }
        return uid
    }

    private fun userTodosCollection(userId: String) =
        db.collection("users").document(userId).collection("todos")

    override fun observeTodos(userId: String): Flow<List<Todo>> = flow {
        require(userId.isNotBlank()) { "userId must not be blank" }
        val path = "users/$userId/todos"
        emitAll(
            userTodosCollection(userId)
                .orderBy("createdAt", Query.Direction.DESCENDING)
                .snapshots()
                .map { snapshot ->
                    snapshot.toObjects(
                        Todo::class.java,
                        DocumentSnapshot.ServerTimestampBehavior.ESTIMATE,
                    )
                }
                .catch { error ->
                    val firestoreError = generateSequence(error) { it.cause }
                        .filterIsInstance<FirebaseFirestoreException>()
                        .firstOrNull()
                    if (firestoreError == null && error is CancellationException) throw error
                    val exceptionToLog = firestoreError ?: (error as? Exception)
                    if (exceptionToLog != null && auth.currentUser?.uid == userId) {
                        handleFirestoreError(exceptionToLog, OperationType.LIST, path)
                    }
                    throw error
                }
        )
    }

    override suspend fun addTodo(userId: String, title: String, done: Boolean): Result<Unit> {
        val trimmedTitle = title.trim()
        var docPath = "users/$userId/todos"
        return try {
            val uid = requireAuthenticatedUserId(userId)
            require(trimmedTitle.isNotEmpty()) { "Task title must not be blank." }
            require(trimmedTitle.length <= MAX_TODO_TITLE_LENGTH) {
                "Task title must be at most $MAX_TODO_TITLE_LENGTH characters."
            }
            val docRef = userTodosCollection(uid).document()
            docPath = docRef.path
            val payload = mapOf(
                "userId" to uid,
                "title" to trimmedTitle,
                "done" to done,
                "createdAt" to FieldValue.serverTimestamp(),
                "updatedAt" to FieldValue.serverTimestamp(),
            )
            docRef.set(payload).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, docPath)
            Result.failure(e)
        }
    }

    override suspend fun toggleTodo(userId: String, todoId: String, done: Boolean): Result<Unit> {
        val docPath = "users/$userId/todos/$todoId"
        return try {
            val uid = requireAuthenticatedUserId(userId)
            require(todoId.isNotBlank()) { "Task ID must not be blank." }
            userTodosCollection(uid)
                .document(todoId)
                .update(
                    mapOf(
                        "done" to done,
                        "updatedAt" to FieldValue.serverTimestamp(),
                    )
                )
                .await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, docPath)
            Result.failure(e)
        }
    }

    override suspend fun deleteTodo(userId: String, todoId: String): Result<Unit> {
        val docPath = "users/$userId/todos/$todoId"
        return try {
            val uid = requireAuthenticatedUserId(userId)
            require(todoId.isNotBlank()) { "Task ID must not be blank." }
            userTodosCollection(uid)
                .document(todoId)
                .delete()
                .await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, docPath)
            Result.failure(e)
        }
    }

    override suspend fun clearCompleted(userId: String, completedTodoIds: List<String>): Result<Unit> {
        val collectionPath = "users/$userId/todos"
        return try {
            val uid = requireAuthenticatedUserId(userId)
            if (completedTodoIds.isEmpty()) return Result.success(Unit)
            val batch = db.batch()
            val col = userTodosCollection(uid)
            completedTodoIds.filter { it.isNotBlank() }.forEach { todoId ->
                batch.delete(col.document(todoId))
            }
            batch.commit().await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, collectionPath)
            Result.failure(e)
        }
    }
}
