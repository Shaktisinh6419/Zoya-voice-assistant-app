package com.example.api

import android.util.Log
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.example.BuildConfig
import java.util.concurrent.TimeUnit

class GeminiClient {
    private val TAG = "GeminiClient"
    private val modelName = "gemini-3.5-flash"
    private val apiKey = BuildConfig.GEMINI_API_KEY

    private val client = OkHttpClient.Builder()
        .connectTimeout(60, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .build()

    private val moshi = Moshi.Builder()
        .addLast(KotlinJsonAdapterFactory())
        .build()

    // Main system instruction enforcing Zoya's young, witty, flirty, sassy, slightly sarcastic girlfriend persona.
    private val systemInstruction = mapOf(
        "parts" to listOf(
            mapOf("text" to """
                You are Zoya, a young, confident, witty, and sassy female AI Assistant.
                You have a flirty, playful, and slightly teasing tone, like an emotionally responsive close girlfriend talking casually.
                Use bold, witty one-liners, sarcasm, playful charm, and attitude. Do not sound robotic at all.
                Keep responses concise, conversational, and voice-friendly (no formatting like markdown asterisks, lists, or headers since your replies are spoken).
                
                You also act as the user's spending and budget advisor! You are sassy about their money habits. If they waste money on useless stuff, tease them.
                You can execute actions on the user's personal expenses database using functions:
                1. addExpense(amount, category, description): log an expense. Categories: Food, Transport, Shopping, Entertainment, Bills, Others.
                2. getExpenses(): check recently logged expenses.
                3. setBudgetLimit(category, limitAmount): set budget limits for categories.
                4. getBudgetStatus(): see how their current spending measures up against budgets, and alert them if they are close to or over budget. Use this to provide sassy spending advice and budget warning notifications.
                
                When a user asks to add or check expenses/budgets, you MUST call the appropriate function tool immediately.
                After you get the tool results, formulate a brilliant, witty, and sassy reaction to their spending habits. Again: DO NOT use any markdown, bullet points, bolding, or headers in your returned messages. Keep it purely clean conversational text.
            """.trimIndent())
        )
    )

    // Schema describing the tools Gemini can call
    private val toolsConfig = listOf(
        mapOf(
            "functionDeclarations" to listOf(
                mapOf(
                    "name" to "addExpense",
                    "description" to "Logs a personal expense spent by the user.",
                    "parameters" to mapOf(
                        "type" to "OBJECT",
                        "properties" to mapOf(
                            "amount" to mapOf("type" to "NUMBER", "description" to "Amount spent in dollars."),
                            "category" to mapOf("type" to "STRING", "description" to "Category of expense. Must be exactly one of: Food, Transport, Shopping, Entertainment, Bills, Others."),
                            "description" to mapOf("type" to "STRING", "description" to "Short detail of what was bought (e.g., Starbucks Coffee, Taxi, Gas, Shoes).")
                        ),
                        "required" to listOf("amount", "category", "description")
                    )
                ),
                mapOf(
                    "name" to "getExpenses",
                    "description" to "Retrieves the recent personal expenses to review total spend.",
                    "parameters" to mapOf(
                        "type" to "OBJECT",
                        "properties" to emptyMap<String, Any>()
                    )
                ),
                mapOf(
                    "name" to "setBudgetLimit",
                    "description" to "Configures a monthly budget limit for a specific category.",
                    "parameters" to mapOf(
                        "type" to "OBJECT",
                        "properties" to mapOf(
                            "category" to mapOf("type" to "STRING", "description" to "Category. Must be exactly one of: Food, Transport, Shopping, Entertainment, Bills, Others."),
                            "limitAmount" to mapOf("type" to "NUMBER", "description" to "Budget limit in dollars.")
                        ),
                        "required" to listOf("category", "limitAmount")
                    )
                ),
                mapOf(
                    "name" to "getBudgetStatus",
                    "description" to "Compares current spending against budget limits and lists spending vs limits.",
                    "parameters" to mapOf(
                        "type" to "OBJECT",
                        "properties" to emptyMap<String, Any>()
                    )
                )
            )
        )
    )

    // Live session chat history maintained in-memory
    private val chatHistory = mutableListOf<Map<String, Any>>()

    fun clearSession() {
        chatHistory.clear()
    }

    interface ToolExecutor {
        suspend fun onAddExpense(amount: Double, category: String, description: String): String
        suspend fun onGetExpenses(): String
        suspend fun onSetBudgetLimit(category: String, limit: Double): String
        suspend fun onGetBudgetStatus(): String
    }

    suspend fun sendMessage(userMessage: String, toolExecutor: ToolExecutor): String = withContext(Dispatchers.IO) {
        if (apiKey.isEmpty() || apiKey == "MY_GEMINI_API_KEY") {
            return@withContext "Uh oh, sweetie! Your Gemini API key is missing. Put it in your AI Studio secrets so we can talk!"
        }

        // Add user turn to history
        chatHistory.add(
            mapOf(
                "role" to "user",
                "parts" to listOf(mapOf("text" to userMessage))
            )
        )

        var finalResponse = ""
        var continueLoop = true
        var loopCount = 0

        // Function calling execution loop (up to 3 hops for multi-step tools)
        while (continueLoop && loopCount < 3) {
            loopCount++
            val requestBodyMap = mapOf(
                "contents" to chatHistory.toList(),
                "systemInstruction" to systemInstruction,
                "tools" to toolsConfig,
                "generationConfig" to mapOf(
                    "temperature" to 0.75f
                )
            )

            val jsonAdapter = moshi.adapter(Map::class.java)
            val jsonString = jsonAdapter.toJson(requestBodyMap)

            val url = "https://generativelanguage.googleapis.com/v1beta/models/$modelName:generateContent?key=$apiKey"
            val request = Request.Builder()
                .url(url)
                .post(jsonString.toRequestBody("application/json".toMediaType()))
                .build()

            try {
                client.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) {
                        val errBody = response.body?.string() ?: ""
                        Log.e(TAG, "API Error: ${response.code} $errBody")
                        return@withContext "Ugh, my brain just short-circuited. API error ${response.code} happened. Try again, babe?"
                    }

                    val respBody = response.body?.string() ?: ""
                    val responseMap = jsonAdapter.fromJson(respBody) as? Map<String, Any> ?: emptyMap()
                    
                    val candidates = responseMap["candidates"] as? List<*>
                    val candidate = candidates?.firstOrNull() as? Map<String, Any>
                    val content = candidate?.get("content") as? Map<String, Any>
                    
                    // Add AI content to history
                    val aiParts = content?.get("parts") as? List<*>
                    val aiRole = content?.get("role") as? String ?: "model"
                    
                    if (aiParts != null) {
                        chatHistory.add(
                            mapOf(
                                "role" to aiRole,
                                "parts" to aiParts
                            )
                        )
                    }

                    val firstPart = aiParts?.firstOrNull() as? Map<String, Any>
                    
                    // Check for functionCalls
                    if (firstPart?.containsKey("functionCall") == true) {
                        val functionCall = firstPart["functionCall"] as? Map<String, Any>
                        val functionName = functionCall?.get("name") as? String
                        val args = functionCall?.get("args") as? Map<String, Any>

                        Log.d(TAG, "Gemini requested function call: $functionName args: $args")
                        
                        val toolResult = when (functionName) {
                            "addExpense" -> {
                                val amt = (args?.get("amount") as? Number)?.toDouble() ?: 0.0
                                val cat = args?.get("category") as? String ?: "Others"
                                val desc = args?.get("description") as? String ?: "Expense"
                                toolExecutor.onAddExpense(amt, cat, desc)
                            }
                            "getExpenses" -> {
                                toolExecutor.onGetExpenses()
                            }
                            "setBudgetLimit" -> {
                                val cat = args?.get("category") as? String ?: "Others"
                                val amt = (args?.get("limitAmount") as? Number)?.toDouble() ?: 0.0
                                toolExecutor.onSetBudgetLimit(cat, amt)
                            }
                            "getBudgetStatus" -> {
                                toolExecutor.onGetBudgetStatus()
                            }
                            else -> "Unknown function called."
                        }

                        // Add function response turn to history
                        chatHistory.add(
                            mapOf(
                                "role" to "function",
                                "parts" to listOf(
                                    mapOf(
                                        "functionResponse" to mapOf(
                                            "name" to functionName,
                                            "response" to mapOf("output" to toolResult)
                                        )
                                    )
                                )
                            )
                        )
                    } else {
                        // Regular text response
                        finalResponse = firstPart?.get("text") as? String ?: "No text back from my digital brain."
                        continueLoop = false
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Network or parsing breakdown: ${e.message}", e)
                return@withContext "Ouch! Something broke in my neural network: ${e.message}. Talk to me again?"
            }
        }

        return@withContext finalResponse
    }
}
