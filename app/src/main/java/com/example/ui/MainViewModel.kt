package com.example.ui

import android.app.Application
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.api.GeminiClient
import com.example.data.BudgetLimit
import com.example.data.Expense
import com.example.data.ExpenseRepository
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import java.util.Calendar

class MainViewModel(
    application: Application,
    private val repository: ExpenseRepository
) : AndroidViewModel(application), GeminiClient.ToolExecutor {

    private val TAG = "MainViewModel"
    private val geminiClient = GeminiClient()

    // --- State Management ---
    enum class ZoyaState {
        OFF, IDLE, THINKING, LISTENING, SPEAKING
    }

    private val _zoyaState = MutableStateFlow(ZoyaState.OFF)
    val zoyaState: StateFlow<ZoyaState> = _zoyaState.asStateFlow()

    private val _volumeLevel = MutableStateFlow(0f)
    val volumeLevel: StateFlow<Float> = _volumeLevel.asStateFlow()

    private val _assistantTranscript = MutableStateFlow("")
    val assistantTranscript: StateFlow<String> = _assistantTranscript.asStateFlow()

    private val _userTranscript = MutableStateFlow("")
    val userTranscript: StateFlow<String> = _userTranscript.asStateFlow()

    private val _errorMessage = MutableStateFlow<String?>(null)
    val errorMessage: StateFlow<String?> = _errorMessage.asStateFlow()

    // Observables mapping straight to DB flows
    val expensesList: StateFlow<List<Expense>> = repository.allExpenses
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val budgetLimitsList: StateFlow<List<BudgetLimit>> = repository.allBudgetLimits
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    // --- Actions ---
    fun togglePower(onSpeakingStart: () -> Unit, onSpeakingFinished: () -> Unit) {
        if (_zoyaState.value == ZoyaState.OFF) {
            _zoyaState.value = ZoyaState.IDLE
            _userTranscript.value = ""
            _assistantTranscript.value = ""
            geminiClient.clearSession()
            
            // Sassy welcome intro phrase matching her personality requested by the user
            val welcomeMsgs = listOf(
                "Zoya is awake, babe! Let's see how much cash you're throwing down the drain today, shall we?",
                "Well, well, look who decided to check their empty pockets. What did we spend money on now?",
                "Finally, some attention! Hey honey. Ready to log your expenses or are we just wasting time like usual? Tell me!"
            )
            val welcomeText = welcomeMsgs.random()
            _assistantTranscript.value = welcomeText
            _zoyaState.value = ZoyaState.SPEAKING
            onSpeakingStart()
        } else {
            _zoyaState.value = ZoyaState.OFF
            _userTranscript.value = ""
            _assistantTranscript.value = ""
            _volumeLevel.value = 0f
            onSpeakingFinished() // Interrupts / stops any voice playing
        }
    }

    fun setZoyaState(state: ZoyaState) {
        _zoyaState.value = state
    }

    fun setVolumeLevel(level: Float) {
        _volumeLevel.value = level
    }

    fun processVoiceInput(voiceText: String) {
        viewModelScope.launch {
            _userTranscript.value = voiceText
            _zoyaState.value = ZoyaState.THINKING
            _assistantTranscript.value = "Thinking..."
            
            val response = geminiClient.sendMessage(voiceText, this@MainViewModel)
            _assistantTranscript.value = response
            _zoyaState.value = ZoyaState.SPEAKING
        }
    }

    fun processDirectText(messageText: String) {
        if (messageText.isBlank()) return
        viewModelScope.launch {
            _userTranscript.value = messageText
            _zoyaState.value = ZoyaState.THINKING
            _assistantTranscript.value = "Thinking..."
            
            val response = geminiClient.sendMessage(messageText, this@MainViewModel)
            _assistantTranscript.value = response
            _zoyaState.value = ZoyaState.SPEAKING
        }
    }

    fun clearError() {
        _errorMessage.value = null
    }

    fun triggerError(msg: String) {
        _errorMessage.value = msg
    }

    // --- Tool Callback Implementations executed dynamically via GeminiClient ---

    override suspend fun onAddExpense(amount: Double, category: String, description: String): String {
        try {
            // Standardize category matching standard labels
            val standardCategory = matchCategory(category)
            val expense = Expense(
                amount = amount,
                category = standardCategory,
                description = description
            )
            repository.insertExpense(expense)

            // Let's analyze spending against limits
            val limits = budgetLimitsList.value
            val currentSpent = getMonthlySpendingForCategory(standardCategory)
            val limitObj = limits.firstOrNull { it.category.equals(standardCategory, ignoreCase = true) }

            var budgetStatus = "Status: Sub-budget. Within limit."
            if (limitObj != null) {
                if (currentSpent > limitObj.limitAmount) {
                    budgetStatus = "Status: BREACHED! Spent $${String.format("%.2f", currentSpent)} which is above budget limit of $${String.format("%.2f", limitObj.limitAmount)}!"
                } else if (currentSpent > limitObj.limitAmount * 0.8) {
                    budgetStatus = "Status: WARNING! Danger zone! Spent $${String.format("%.2f", currentSpent)} which is close to budget limit of $${String.format("%.2f", limitObj.limitAmount)}."
                }
            }

            Log.d(TAG, "Tool output addExpense executed. status: $budgetStatus")
            return "SUCCESS: Logged expense of $$amount for '$description' in '$standardCategory' category. " +
                    "Current total this month for $standardCategory is now $${String.format("%.2f", currentSpent)}. " +
                    budgetStatus
        } catch (e: Exception) {
            return "ERROR: Failed to save the expense: ${e.message}"
        }
    }

    override suspend fun onGetExpenses(): String {
        try {
            val list = expensesList.value
            if (list.isEmpty()) {
                return "Your expense log is completely empty, clean slate! You haven't spent local cash on anything yet."
            }

            val curMonthExpenses = getExpensesForCurrentMonth(list)
            if (curMonthExpenses.isEmpty()) {
                return "You haven't logged any purchases in this current month. Look at you saving cash like a grown up!"
            }

            val summaryMap = curMonthExpenses.groupBy { it.category }
            val statsText = summaryMap.entries.joinToString(separator = "; ") { entry ->
                val catSum = entry.value.sumOf { it.amount }
                "${entry.key}: $${String.format("%.2f", catSum)}"
            }

            val recentList = curMonthExpenses.take(5).joinToString(separator = "\n") {
                "- $${it.amount} on '${it.description}' (${it.category})"
            }

            val totalMonth = curMonthExpenses.sumOf { it.amount }
            return "SUCCESS: Found recent purchases.\n" +
                    "Total spend this month: $${String.format("%.2f", totalMonth)}.\n" +
                    "Spend by category: $statsText.\n" +
                    "Most recent items:\n$recentList"
        } catch (e: Exception) {
            return "ERROR: Failed to query expenses: ${e.message}"
        }
    }

    override suspend fun onSetBudgetLimit(category: String, limit: Double): String {
        try {
            val standardCategory = matchCategory(category)
            val budgetLimit = BudgetLimit(category = standardCategory, limitAmount = limit)
            repository.insertBudgetLimit(budgetLimit)
            return "SUCCESS: Configured a monthly budget limit of $${String.format("%.2f", limit)} for '$standardCategory' category."
        } catch (e: Exception) {
            return "ERROR: Failed to set budget limit: ${e.message}"
        }
    }

    override suspend fun onGetBudgetStatus(): String {
        try {
            val limits = budgetLimitsList.value
            val currentExpenses = expensesList.value
            val curMonthExpenses = getExpensesForCurrentMonth(currentExpenses)

            if (limits.isEmpty()) {
                return "ALERT: You haven't configured any category budget limits yet! Set limits using setBudgetLimit first so Zoya can keep watch."
            }

            val spentByCategory = curMonthExpenses.groupBy { it.category }
                .mapValues { entry -> entry.value.sumOf { it.amount } }

            val breakdown = StringBuilder()
            var alertBreached = false
            limits.forEach { limit ->
                val spent = spentByCategory[limit.category] ?: 0.0
                val remaining = limit.limitAmount - spent
                if (spent > limit.limitAmount) {
                    alertBreached = true
                    breakdown.append("- ${limit.category}: Spent $${String.format("%.2f", spent)} / Limit $${String.format("%.2f", limit.limitAmount)} (BREACHED!).\n")
                } else {
                    breakdown.append("- ${limit.category}: Spent $${String.format("%.2f", spent)} / Limit $${String.format("%.2f", limit.limitAmount)} (Remaining: $${String.format("%.2f", remaining)}).\n")
                }
            }

            val breachSassyPrefix = if (alertBreached) "WARNING: BREACH ALERTS FOUND!\n" else "STATUS: You're pretty safe.\n"
            return "SUCCESS: Loaded budget limits.\n" + breachSassyPrefix + breakdown.toString()
        } catch (e: Exception) {
            return "ERROR: Failed to fetch budget progress: ${e.message}"
        }
    }

    // --- Helpers ---

    private fun matchCategory(category: String): String {
        val cat = category.trim()
        val options = listOf("Food", "Transport", "Shopping", "Entertainment", "Bills", "Others")
        val match = options.firstOrNull { it.equals(cat, ignoreCase = true) }
        return match ?: "Others"
    }

    private fun getMonthlySpendingForCategory(category: String): Double {
        val list = expensesList.value
        val curMonthExpenses = getExpensesForCurrentMonth(list)
        return curMonthExpenses.filter { it.category.equals(category, ignoreCase = true) }.sumOf { it.amount }
    }

    private fun getExpensesForCurrentMonth(list: List<Expense>): List<Expense> {
        val now = Calendar.getInstance()
        val curYear = now.get(Calendar.YEAR)
        val curMonth = now.get(Calendar.MONTH)

        val cal = Calendar.getInstance()
        return list.filter {
            cal.timeInMillis = it.timestamp
            cal.get(Calendar.YEAR) == curYear && cal.get(Calendar.MONTH) == curMonth
        }
    }

    fun deleteExpense(expense: Expense) {
        viewModelScope.launch {
            repository.deleteExpense(expense)
        }
    }

    fun clearAllData() {
        viewModelScope.launch {
            repository.clearAll()
        }
    }
}
