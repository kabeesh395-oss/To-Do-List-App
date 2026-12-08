package com.example.viewmodel

import android.util.Log
import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.TodoRepository
import com.example.model.MAX_TODO_TITLE_LENGTH
import com.example.model.Todo
import com.example.model.TodoFilter
import com.google.firebase.firestore.FirebaseFirestoreException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

sealed interface TodoListUiState {
    data object Loading : TodoListUiState

    @Immutable
    data class Success(
        val allTodos: List<Todo>,
        val visibleTodos: List<Todo>,
        val filter: TodoFilter,
        val remainingCount: Int,
        val completedCount: Int,
    ) : TodoListUiState

    @Immutable
    data class Error(val message: String) : TodoListUiState
}

sealed interface TodoSnackbarEvent {
    data class TaskDeleted(val deletedTodo: Todo) : TodoSnackbarEvent
    data class ActionError(val message: String) : TodoSnackbarEvent
}

@OptIn(ExperimentalCoroutinesApi::class)
class TodoViewModel(
    private val repository: TodoRepository,
    private val currentUserId: String,
) : ViewModel() {

    private val retryTrigger = MutableStateFlow(0)
    private val _selectedFilter = MutableStateFlow(TodoFilter.ALL)

    private val _draftTitle = MutableStateFlow("")
    val draftTitle: StateFlow<String> = _draftTitle.asStateFlow()

    private val _inputError = MutableStateFlow<String?>(null)
    val inputError: StateFlow<String?> = _inputError.asStateFlow()

    private val _snackbarEvents = MutableSharedFlow<TodoSnackbarEvent>(extraBufferCapacity = 4)
    val snackbarEvents: SharedFlow<TodoSnackbarEvent> = _snackbarEvents.asSharedFlow()

    private val todosStream = retryTrigger.flatMapLatest {
        repository.observeTodos(currentUserId)
            .map<List<Todo>, StreamState> { StreamState.Data(it) }
            .catch { error ->
                val firestoreError = generateSequence(error) { it.cause }
                    .filterIsInstance<FirebaseFirestoreException>()
                    .firstOrNull()
                if (firestoreError == null && error is CancellationException) throw error
                val rootError = firestoreError ?: error
                Log.w(TAG, "Error observing todos", rootError)
                emit(StreamState.Error(rootError.localizedMessage ?: "Failed to load tasks."))
            }
    }

    val uiState: StateFlow<TodoListUiState> = combine(todosStream, _selectedFilter) { stream, filter ->
        when (stream) {
            is StreamState.Error -> TodoListUiState.Error(stream.message)
            is StreamState.Data -> {
                val allTodos = stream.todos
                val remaining = allTodos.count { !it.done }
                val completed = allTodos.size - remaining
                val visible = when (filter) {
                    TodoFilter.ALL -> allTodos
                    TodoFilter.ACTIVE -> allTodos.filter { !it.done }
                    TodoFilter.COMPLETED -> allTodos.filter { it.done }
                }
                TodoListUiState.Success(
                    allTodos = allTodos,
                    visibleTodos = visible,
                    filter = filter,
                    remainingCount = remaining,
                    completedCount = completed,
                )
            }
        }
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
        initialValue = TodoListUiState.Loading,
    )

    fun onDraftTitleChange(value: String) {
        _draftTitle.value = value
        if (_inputError.value != null && value.trim().length <= MAX_TODO_TITLE_LENGTH) {
            _inputError.value = null
        }
    }

    fun addTodo() {
        val trimmed = _draftTitle.value.trim()
        if (trimmed.isEmpty()) {
            // Silently ignore empty or whitespace-only input per guide requirements
            if (_draftTitle.value.isNotEmpty()) {
                _draftTitle.value = ""
            }
            return
        }
        if (trimmed.length > MAX_TODO_TITLE_LENGTH) {
            _inputError.value = "Keep tasks under $MAX_TODO_TITLE_LENGTH characters."
            return
        }
        _inputError.value = null
        _draftTitle.value = ""
        viewModelScope.launch {
            val result = repository.addTodo(currentUserId, trimmed)
            result.onFailure { error ->
                _snackbarEvents.tryEmit(
                    TodoSnackbarEvent.ActionError(error.localizedMessage ?: "Could not add task.")
                )
            }
        }
    }

    fun toggleTodo(todo: Todo) {
        if (todo.id.isBlank()) return
        viewModelScope.launch {
            val result = repository.toggleTodo(currentUserId, todo.id, !todo.done)
            result.onFailure { error ->
                _snackbarEvents.tryEmit(
                    TodoSnackbarEvent.ActionError(error.localizedMessage ?: "Could not update task.")
                )
            }
        }
    }

    fun deleteTodo(todo: Todo) {
        if (todo.id.isBlank()) return
        viewModelScope.launch {
            val result = repository.deleteTodo(currentUserId, todo.id)
            result.onSuccess {
                _snackbarEvents.tryEmit(TodoSnackbarEvent.TaskDeleted(todo))
            }.onFailure { error ->
                _snackbarEvents.tryEmit(
                    TodoSnackbarEvent.ActionError(error.localizedMessage ?: "Could not delete task.")
                )
            }
        }
    }

    fun undoDelete(todo: Todo) {
        viewModelScope.launch {
            val result = repository.addTodo(currentUserId, todo.title, todo.done)
            result.onFailure { error ->
                _snackbarEvents.tryEmit(
                    TodoSnackbarEvent.ActionError(error.localizedMessage ?: "Could not restore task.")
                )
            }
        }
    }

    fun selectFilter(filter: TodoFilter) {
        _selectedFilter.value = filter
    }

    fun clearCompleted() {
        val current = uiState.value as? TodoListUiState.Success ?: return
        val completedIds = current.allTodos.filter { it.done }.map { it.id }
        if (completedIds.isEmpty()) return
        viewModelScope.launch {
            val result = repository.clearCompleted(currentUserId, completedIds)
            result.onFailure { error ->
                _snackbarEvents.tryEmit(
                    TodoSnackbarEvent.ActionError(error.localizedMessage ?: "Could not clear completed tasks.")
                )
            }
        }
    }

    fun retry() {
        retryTrigger.value += 1
    }

    private sealed interface StreamState {
        data class Data(val todos: List<Todo>) : StreamState
        data class Error(val message: String) : StreamState
    }

    private companion object {
        const val TAG = "TodoViewModel"
        const val STOP_TIMEOUT_MILLIS = 5_000L
    }
}
