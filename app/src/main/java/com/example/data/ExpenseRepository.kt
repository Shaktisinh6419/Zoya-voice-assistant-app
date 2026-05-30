package com.example.data

import kotlinx.coroutines.flow.Flow

class ExpenseRepository(private val expenseDao: ExpenseDao) {
    val allExpenses: Flow<List<Expense>> = expenseDao.getAllExpenses()
    val allBudgetLimits: Flow<List<BudgetLimit>> = expenseDao.getAllBudgetLimits()

    suspend fun insertExpense(expense: Expense) {
        expenseDao.insertExpense(expense)
    }

    suspend fun deleteExpense(expense: Expense) {
        expenseDao.deleteExpense(expense)
    }

    suspend fun clearAll() {
        expenseDao.clearExpenses()
        expenseDao.clearBudgetLimits()
    }

    suspend fun insertBudgetLimit(budgetLimit: BudgetLimit) {
        expenseDao.insertBudgetLimit(budgetLimit)
    }

    suspend fun getBudgetLimitForCategory(category: String): BudgetLimit? {
        return expenseDao.getBudgetLimitForCategory(category)
    }
}
