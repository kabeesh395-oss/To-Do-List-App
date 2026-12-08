package com.example

import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import com.example.data.TodoRepository
import com.example.model.Todo
import com.example.ui.theme.TodoAppTheme
import com.example.ui.todo.TodoScreen
import com.example.viewmodel.TodoViewModel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

private class UiTestTodoRepository : TodoRepository {
    private val todos = MutableStateFlow<List<Todo>>(emptyList())
    private var seq = 1

    override fun observeTodos(userId: String): Flow<List<Todo>> = todos

    override suspend fun addTodo(userId: String, title: String, done: Boolean): Result<Unit> {
        val item = Todo(id = "ui_todo_${seq++}", userId = userId, title = title.trim(), done = done)
        todos.value = listOf(item) + todos.value
        return Result.success(Unit)
    }

    override suspend fun toggleTodo(userId: String, todoId: String, done: Boolean): Result<Unit> {
        todos.value = todos.value.map { if (it.id == todoId) it.copy(done = done) else it }
        return Result.success(Unit)
    }

    override suspend fun deleteTodo(userId: String, todoId: String): Result<Unit> {
        todos.value = todos.value.filterNot { it.id == todoId }
        return Result.success(Unit)
    }

    override suspend fun clearCompleted(userId: String, completedTodoIds: List<String>): Result<Unit> {
        val ids = completedTodoIds.toSet()
        todos.value = todos.value.filterNot { it.id in ids }
        return Result.success(Unit)
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class TodoScreenRobolectricTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    fun `empty state appears initially and full add complete delete flow updates counter`() {
        val repository = UiTestTodoRepository()
        val viewModel = TodoViewModel(repository = repository, currentUserId = "test_user")

        composeTestRule.setContent {
            TodoAppTheme(dynamicColor = false) {
                val uiState by viewModel.uiState.collectAsState()
                val draftTitle by viewModel.draftTitle.collectAsState()
                val inputError by viewModel.inputError.collectAsState()
                val snackbarHostState = remember { SnackbarHostState() }

                TodoScreen(
                    uiState = uiState,
                    draftTitle = draftTitle,
                    inputError = inputError,
                    userEmail = "tester@example.com",
                    snackbarHostState = snackbarHostState,
                    onDraftTitleChange = viewModel::onDraftTitleChange,
                    onAddTodo = viewModel::addTodo,
                    onToggleTodo = viewModel::toggleTodo,
                    onDeleteTodo = viewModel::deleteTodo,
                    onSelectFilter = viewModel::selectFilter,
                    onClearCompleted = viewModel::clearCompleted,
                    onRetry = viewModel::retry,
                    onSignOut = {},
                )
            }
        }

        composeTestRule.waitForIdle()

        // 1. Empty state is visible and counter reads 0 left
        composeTestRule.onNodeWithTag("top_bar_title").assertTextEquals("To-Do (0 left)")
        composeTestRule.onNodeWithText("Nothing to do. Add a task!").assertIsDisplayed()

        // 2. Blank input is ignored
        composeTestRule.onNodeWithTag("new_task_input").performTextInput("   ")
        composeTestRule.onNodeWithTag("add_task_button").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("top_bar_title").assertTextEquals("To-Do (0 left)")
        composeTestRule.onNodeWithText("Nothing to do. Add a task!").assertIsDisplayed()

        // 3. Add five tasks
        val tasks = listOf("Buy coffee", "Write tests", "Audit rules", "Ship APK", "Celebrate")
        tasks.forEach { title ->
            composeTestRule.onNodeWithTag("new_task_input").performTextInput(title)
            composeTestRule.onNodeWithTag("add_task_button").performClick()
            composeTestRule.waitForIdle()
        }
        composeTestRule.onNodeWithTag("top_bar_title").assertTextEquals("To-Do (5 left)")

        // 4. Complete two tasks
        composeTestRule.onNodeWithTag("todo_checkbox_ui_todo_1").performClick()
        composeTestRule.onNodeWithTag("todo_checkbox_ui_todo_2").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("top_bar_title").assertTextEquals("To-Do (3 left)")

        // 5. Delete one incomplete task -> 2 left
        composeTestRule.onNodeWithTag("todo_delete_ui_todo_3").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("top_bar_title").assertTextEquals("To-Do (2 left)")
    }
}
