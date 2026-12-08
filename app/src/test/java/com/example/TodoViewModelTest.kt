package com.example

import com.example.data.TodoRepository
import com.example.model.MAX_TODO_TITLE_LENGTH
import com.example.model.Todo
import com.example.model.TodoFilter
import com.example.viewmodel.TodoListUiState
import com.example.viewmodel.TodoViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

private class InMemoryTodoRepository : TodoRepository {
    private val todosFlow = MutableStateFlow<List<Todo>>(emptyList())
    private var nextId = 1

    override fun observeTodos(userId: String): Flow<List<Todo>> = todosFlow

    override suspend fun addTodo(userId: String, title: String, done: Boolean): Result<Unit> {
        val newTodo = Todo(
            id = "todo_${nextId++}",
            userId = userId,
            title = title.trim(),
            done = done,
        )
        todosFlow.value = listOf(newTodo) + todosFlow.value
        return Result.success(Unit)
    }

    override suspend fun toggleTodo(userId: String, todoId: String, done: Boolean): Result<Unit> {
        todosFlow.value = todosFlow.value.map { todo ->
            if (todo.id == todoId) todo.copy(done = done) else todo
        }
        return Result.success(Unit)
    }

    override suspend fun deleteTodo(userId: String, todoId: String): Result<Unit> {
        todosFlow.value = todosFlow.value.filterNot { it.id == todoId }
        return Result.success(Unit)
    }

    override suspend fun clearCompleted(userId: String, completedTodoIds: List<String>): Result<Unit> {
        val idSet = completedTodoIds.toSet()
        todosFlow.value = todosFlow.value.filterNot { it.id in idSet }
        return Result.success(Unit)
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class TodoViewModelTest {

    private val testDispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `guide step 8 - add five tasks, complete two, delete one and confirm counter`() = runTest(testDispatcher) {
        val repository = InMemoryTodoRepository()
        val viewModel = TodoViewModel(repository = repository, currentUserId = "user_1")
        val collectJob = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            viewModel.uiState.collect()
        }

        // Add five tasks
        listOf("Task 1", "Task 2", "Task 3", "Task 4", "Task 5").forEach { title ->
            viewModel.onDraftTitleChange(title)
            viewModel.addTodo()
        }
        advanceUntilIdle()

        val afterAdd = viewModel.uiState.value as TodoListUiState.Success
        assertEquals(5, afterAdd.allTodos.size)
        assertEquals(5, afterAdd.remainingCount)
        assertEquals(0, afterAdd.completedCount)
        // Verify every item has a unique key
        assertEquals(5, afterAdd.allTodos.map { it.id }.toSet().size)

        // Complete two tasks
        viewModel.toggleTodo(afterAdd.allTodos[0])
        viewModel.toggleTodo(afterAdd.allTodos[1])
        advanceUntilIdle()

        val afterComplete = viewModel.uiState.value as TodoListUiState.Success
        assertEquals(3, afterComplete.remainingCount)
        assertEquals(2, afterComplete.completedCount)

        // Delete one active (not done) task -> remaining drops from 3 to 2
        val activeToDelete = afterComplete.allTodos.first { !it.done }
        viewModel.deleteTodo(activeToDelete)
        advanceUntilIdle()

        val afterDelete = viewModel.uiState.value as TodoListUiState.Success
        assertEquals(4, afterDelete.allTodos.size)
        assertEquals(2, afterDelete.remainingCount)
        assertEquals(2, afterDelete.completedCount)

        // Undo restores the deleted task and brings remaining back to 3
        viewModel.undoDelete(activeToDelete)
        advanceUntilIdle()

        val afterUndo = viewModel.uiState.value as TodoListUiState.Success
        assertEquals(5, afterUndo.allTodos.size)
        assertEquals(3, afterUndo.remainingCount)

        collectJob.cancel()
    }

    @Test
    fun `empty and blank tasks are ignored and valid tasks are trimmed`() = runTest(testDispatcher) {
        val repository = InMemoryTodoRepository()
        val viewModel = TodoViewModel(repository = repository, currentUserId = "user_1")
        val collectJob = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            viewModel.uiState.collect()
        }

        viewModel.onDraftTitleChange("")
        viewModel.addTodo()
        viewModel.onDraftTitleChange("     \t  ")
        viewModel.addTodo()
        advanceUntilIdle()

        val emptyState = viewModel.uiState.value as TodoListUiState.Success
        assertTrue(emptyState.allTodos.isEmpty())
        assertEquals(0, emptyState.remainingCount)
        assertEquals("", viewModel.draftTitle.value)

        viewModel.onDraftTitleChange("   Review Material 3 specs   ")
        viewModel.addTodo()
        advanceUntilIdle()

        val state = viewModel.uiState.value as TodoListUiState.Success
        assertEquals(1, state.allTodos.size)
        assertEquals("Review Material 3 specs", state.allTodos.first().title)
        assertEquals("", viewModel.draftTitle.value)

        collectJob.cancel()
    }

    @Test
    fun `oversized title sets validation error and does not add task`() = runTest(testDispatcher) {
        val repository = InMemoryTodoRepository()
        val viewModel = TodoViewModel(repository = repository, currentUserId = "user_1")
        val collectJob = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            viewModel.uiState.collect()
        }

        viewModel.onDraftTitleChange("a".repeat(MAX_TODO_TITLE_LENGTH + 1))
        viewModel.addTodo()
        advanceUntilIdle()

        assertNotNull(viewModel.inputError.value)
        val state = viewModel.uiState.value as TodoListUiState.Success
        assertTrue(state.allTodos.isEmpty())

        viewModel.onDraftTitleChange("Short task")
        assertNull(viewModel.inputError.value)

        collectJob.cancel()
    }

    @Test
    fun `filters and clearCompleted work accurately`() = runTest(testDispatcher) {
        val repository = InMemoryTodoRepository()
        val viewModel = TodoViewModel(repository = repository, currentUserId = "user_1")
        val collectJob = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            viewModel.uiState.collect()
        }

        viewModel.onDraftTitleChange("Alpha")
        viewModel.addTodo()
        viewModel.onDraftTitleChange("Beta")
        viewModel.addTodo()
        advanceUntilIdle()

        val firstTodo = (viewModel.uiState.value as TodoListUiState.Success).allTodos.first()
        viewModel.toggleTodo(firstTodo)
        advanceUntilIdle()

        viewModel.selectFilter(TodoFilter.ACTIVE)
        advanceUntilIdle()
        assertEquals(1, (viewModel.uiState.value as TodoListUiState.Success).visibleTodos.size)

        viewModel.selectFilter(TodoFilter.COMPLETED)
        advanceUntilIdle()
        assertEquals(1, (viewModel.uiState.value as TodoListUiState.Success).visibleTodos.size)

        viewModel.clearCompleted()
        viewModel.selectFilter(TodoFilter.ALL)
        advanceUntilIdle()
        val afterClear = viewModel.uiState.value as TodoListUiState.Success
        assertEquals(1, afterClear.allTodos.size)
        assertEquals(1, afterClear.remainingCount)
        assertEquals(0, afterClear.completedCount)

        collectJob.cancel()
    }
}
