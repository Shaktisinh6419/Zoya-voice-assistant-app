package com.example.data

import androidx.room.*
import kotlinx.coroutines.flow.Flow

@Dao
interface ExpenseDao {
    @Query("SELECT * FROM expenses ORDER BY timestamp DESC")
    fun getAllExpenses(): Flow<List<Expense>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertExpense(expense: Expense)

    @Delete
    suspend fun deleteExpense(expense: Expense)

    @Query("DELETE FROM expenses")
    suspend fun clearExpenses()

    @Query("SELECT * FROM budget_limits")
    fun getAllBudgetLimits(): Flow<List<BudgetLimit>>

    @Query("SELECT * FROM budget_limits WHERE category = :category LIMIT 1")
    suspend fun getBudgetLimitForCategory(category: String): BudgetLimit?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertBudgetLimit(budgetLimit: BudgetLimit)

    @Query("DELETE FROM budget_limits")
    suspend fun clearBudgetLimits()
}
