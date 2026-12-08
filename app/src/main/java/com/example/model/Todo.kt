package com.example.model

import androidx.annotation.Keep
import androidx.compose.runtime.Immutable
import com.google.firebase.Timestamp
import com.google.firebase.firestore.DocumentId
import com.google.firebase.firestore.IgnoreExtraProperties
import com.google.firebase.firestore.ServerTimestamp

const val MAX_TODO_TITLE_LENGTH = 200

@Keep
@IgnoreExtraProperties
@Immutable
data class Todo(
    @DocumentId val id: String = "",
    val userId: String = "",
    val title: String = "",
    val done: Boolean = false,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null,
)

enum class TodoFilter {
    ALL,
    ACTIVE,
    COMPLETED,
}
