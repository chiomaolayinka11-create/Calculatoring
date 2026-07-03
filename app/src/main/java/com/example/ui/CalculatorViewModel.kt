package com.example.ui

import android.app.Application
import android.graphics.Bitmap
import android.util.Base64
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.BuildConfig
import com.example.data.CalculatorDatabase
import com.example.data.HistoryItem
import com.example.data.HistoryRepository
import com.example.network.Content
import com.example.network.GeminiRequest
import com.example.network.GenerationConfig
import com.example.network.InlineData
import com.example.network.MathSolution
import com.example.network.Part
import com.example.network.RetrofitClient
import com.example.utils.MathEvaluator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream

class CalculatorViewModel(application: Application) : AndroidViewModel(application) {

    private val db = CalculatorDatabase.getDatabase(application)
    private val repository = HistoryRepository(db.historyDao())

    // UI States
    private val _stdDisplay = MutableStateFlow("0")
    val stdDisplay: StateFlow<String> = _stdDisplay.asStateFlow()

    private val _stdPreview = MutableStateFlow("")
    val stdPreview: StateFlow<String> = _stdPreview.asStateFlow()

    private val _aiInput = MutableStateFlow("")
    val aiInput: StateFlow<String> = _aiInput.asStateFlow()

    private val _aiLoading = MutableStateFlow(false)
    val aiLoading: StateFlow<Boolean> = _aiLoading.asStateFlow()

    private val _isHandwritingLoading = MutableStateFlow(false)
    val isHandwritingLoading: StateFlow<Boolean> = _isHandwritingLoading.asStateFlow()

    private val _aiError = MutableStateFlow<String?>(null)
    val aiError: StateFlow<String?> = _aiError.asStateFlow()

    private val _aiSolution = MutableStateFlow<MathSolution?>(null)
    val aiSolution: StateFlow<MathSolution?> = _aiSolution.asStateFlow()

    // Flow of history from database
    val historyItems: StateFlow<List<HistoryItem>> = repository.allHistory
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = emptyList()
        )

    // Check if API key is configured correctly
    val isApiKeyConfigured: Boolean
        get() {
            val key = BuildConfig.GEMINI_API_KEY
            return key.isNotEmpty() && key != "MY_GEMINI_API_KEY"
        }

    // --- Standard Calculator Logic ---
    fun onButtonClick(btn: String) {
        viewModelScope.launch {
            when (btn) {
                "C" -> {
                    _stdDisplay.value = "0"
                    _stdPreview.value = ""
                }
                "⌫" -> {
                    val current = _stdDisplay.value
                    _stdDisplay.value = if (current.length <= 1) "0" else current.dropLast(1)
                    updatePreview()
                }
                "=" -> {
                    val expression = _stdDisplay.value
                    try {
                        val resultVal = MathEvaluator.evaluate(expression)
                        val formattedResult = MathEvaluator.formatResult(resultVal)
                        if (formattedResult != "Error") {
                            // Save to database
                            val item = HistoryItem(
                                type = "std",
                                expression = expression,
                                result = formattedResult
                            )
                            repository.insert(item)
                            _stdDisplay.value = formattedResult
                            _stdPreview.value = ""
                        } else {
                            showStdError()
                        }
                    } catch (e: Exception) {
                        showStdError()
                    }
                }
                else -> {
                    val current = _stdDisplay.value
                    if (current == "0" && btn !in listOf("+", "-", "×", "÷")) {
                        _stdDisplay.value = btn
                    } else {
                        // Prevent consecutive operators
                        val lastChar = current.lastOrNull()?.toString() ?: ""
                        val operators = listOf("+", "-", "×", "÷")
                        if (btn in operators && lastChar in operators) {
                            _stdDisplay.value = current.dropLast(1) + btn
                        } else {
                            _stdDisplay.value = current + btn
                        }
                    }
                    updatePreview()
                }
            }
        }
    }

    private fun updatePreview() {
        val expression = _stdDisplay.value
        // If expression contains at least one operator, try evaluating it in real-time
        val containsOperator = expression.any { it in listOf('+', '-', '×', '÷') }
        if (containsOperator) {
            try {
                val resultVal = MathEvaluator.evaluate(expression)
                val formatted = MathEvaluator.formatResult(resultVal)
                _stdPreview.value = if (formatted != "Error" && formatted != expression) formatted else ""
            } catch (e: Exception) {
                _stdPreview.value = ""
            }
        } else {
            _stdPreview.value = ""
        }
    }

    private fun showStdError() {
        _stdDisplay.value = "Error"
        _stdPreview.value = ""
        viewModelScope.launch {
            kotlinx.coroutines.delay(1000)
            _stdDisplay.value = "0"
        }
    }

    // --- AI conversational solver ---
    fun setAiInput(text: String) {
        _aiInput.value = text
    }

    fun clearAiError() {
        _aiError.value = null
    }

    fun dismissSolution() {
        _aiSolution.value = null
    }

    fun solveWithAI() {
        val query = _aiInput.value.trim()
        if (query.isEmpty()) return

        if (!isApiKeyConfigured) {
            _aiError.value = "Gemini API key is not configured. Please add it via the Secrets panel in AI Studio."
            return
        }

        _aiLoading.value = true
        _aiError.value = null
        _aiSolution.value = null

        viewModelScope.launch(Dispatchers.IO) {
            val systemPrompt = """
                You are an expert AI math solver. Solve the user's mathematical question or word problem step-by-step.
                You MUST respond strictly in valid, structured JSON format with three exact keys. No conversational text outside the JSON.
                JSON Keys:
                1. "expression": The math equation or question text identified from the user query.
                2. "answer": The short, concise final answer.
                3. "steps": An array of strings explaining the logical steps taken to reach the answer.
                
                Keep the steps clear, encouraging, and easy to understand.
            """.trimIndent()

            val request = GeminiRequest(
                contents = listOf(Content(parts = listOf(Part(text = query)))),
                generationConfig = GenerationConfig(responseMimeType = "application/json", temperature = 0.1f),
                systemInstruction = Content(parts = listOf(Part(text = systemPrompt)))
            )

            try {
                val response = RetrofitClient.geminiService.generateContent(BuildConfig.GEMINI_API_KEY, request)
                val textResponse = response.candidates?.firstOrNull()?.content?.parts?.firstOrNull()?.text
                Log.d("CalculatorVM", "Gemini Response: $textResponse")

                if (textResponse != null) {
                    val solution = withContext(Dispatchers.Default) {
                        try {
                            RetrofitClient.mathSolutionAdapter.fromJson(textResponse)
                        } catch (e: Exception) {
                            Log.e("CalculatorVM", "JSON parsing failed", e)
                            null
                        }
                    }

                    if (solution != null) {
                        // Serialize steps back to list for DB storage
                        val stepsStr = RetrofitClient.moshi.adapter(List::class.java)
                            .toJson(solution.steps)

                        // Save to history
                        val historyItem = HistoryItem(
                            type = "ai",
                            expression = solution.expression,
                            result = solution.answer,
                            stepsJson = stepsStr
                        )
                        repository.insert(historyItem)

                        _aiSolution.value = solution
                        _aiInput.value = ""
                    } else {
                        // Fallback in case response didn't match the model schema exactly
                        _aiError.value = "Failed to parse AI solution. Please try again with a different query."
                    }
                } else {
                    _aiError.value = "Received an empty response from AI."
                }
            } catch (e: Exception) {
                Log.e("CalculatorVM", "API Call failed", e)
                _aiError.value = "Network or API Error: ${e.localizedMessage ?: "Unknown error"}"
            } finally {
                _aiLoading.value = false
            }
        }
    }

    // --- Handwriting / Draw & Solve ---
    fun solveHandwritten(bitmap: Bitmap) {
        if (!isApiKeyConfigured) {
            _aiError.value = "Gemini API key is not configured. Please add it via the Secrets panel in AI Studio."
            return
        }

        _isHandwritingLoading.value = true
        _aiError.value = null
        _aiSolution.value = null

        viewModelScope.launch(Dispatchers.IO) {
            // Compress bitmap to base64
            val base64Image = bitmapToBase64(bitmap)
            if (base64Image == null) {
                _aiError.value = "Failed to process drawn canvas."
                _isHandwritingLoading.value = false
                return@launch
            }

            val systemPrompt = """
                You are a handwriting math recognition expert.
                Identify the math expression, calculation, or equation written in the provided canvas image.
                Solve it step-by-step, and return the solution strictly in valid, structured JSON format with three exact keys. No other text.
                JSON Keys:
                1. "expression": The math equation or problem identified in the image (e.g. "3x + 1 = 10").
                2. "answer": The short, concise final answer (e.g. "x = 3").
                3. "steps": An array of strings explaining how to solve it.
                
                If the canvas is empty, drawn on randomly with no math, or unreadable, return:
                {
                  "expression": "Empty or unrecognized drawing",
                  "answer": "N/A",
                  "steps": ["Draw a clear math equation or expression like '2 + 5' or '3y = 9' on the canvas and try again."]
                }
            """.trimIndent()

            val request = GeminiRequest(
                contents = listOf(
                    Content(
                        parts = listOf(
                            Part(text = "Identify and solve the handwritten math in this image."),
                            Part(inlineData = InlineData(mimeType = "image/jpeg", data = base64Image))
                        )
                    )
                ),
                generationConfig = GenerationConfig(responseMimeType = "application/json", temperature = 0.1f),
                systemInstruction = Content(parts = listOf(Part(text = systemPrompt)))
            )

            try {
                val response = RetrofitClient.geminiService.generateContent(BuildConfig.GEMINI_API_KEY, request)
                val textResponse = response.candidates?.firstOrNull()?.content?.parts?.firstOrNull()?.text
                Log.d("CalculatorVM", "Handwriting Gemini Response: $textResponse")

                if (textResponse != null) {
                    val solution = withContext(Dispatchers.Default) {
                        try {
                            RetrofitClient.mathSolutionAdapter.fromJson(textResponse)
                        } catch (e: Exception) {
                            Log.e("CalculatorVM", "JSON parsing failed", e)
                            null
                        }
                    }

                    if (solution != null) {
                        val stepsStr = RetrofitClient.moshi.adapter(List::class.java)
                            .toJson(solution.steps)

                        // Save to history
                        val historyItem = HistoryItem(
                            type = "handwritten",
                            expression = solution.expression,
                            result = solution.answer,
                            stepsJson = stepsStr
                        )
                        repository.insert(historyItem)

                        _aiSolution.value = solution
                    } else {
                        _aiError.value = "Failed to parse handwriting solution. Ensure you draw clearly!"
                    }
                } else {
                    _aiError.value = "Received an empty response from AI."
                }
            } catch (e: Exception) {
                Log.e("CalculatorVM", "Handwriting API Call failed", e)
                _aiError.value = "Network or API Error: ${e.localizedMessage ?: "Unknown error"}"
            } finally {
                _isHandwritingLoading.value = false
            }
        }
    }

    private fun bitmapToBase64(bitmap: Bitmap): String? {
        return try {
            val outputStream = ByteArrayOutputStream()
            bitmap.compress(Bitmap.CompressFormat.JPEG, 80, outputStream)
            val bytes = outputStream.toByteArray()
            Base64.encodeToString(bytes, Base64.NO_WRAP)
        } catch (e: Exception) {
            Log.e("CalculatorVM", "Bitmap conversion failed", e)
            null
        }
    }

    // --- History actions ---
    fun deleteHistoryItem(id: Long) {
        viewModelScope.launch {
            repository.deleteById(id)
        }
    }

    fun clearAllHistory() {
        viewModelScope.launch {
            repository.clearAll()
        }
    }

    // Export result to standard calculator: strips text and non-numeric variables
    fun exportResultToCalc(resultStr: String) {
        // Strip variables/text and keep numbers, decimals, signs
        // e.g. "x = 5.23" -> "5.23"
        // e.g. "$12.75" -> "12.75"
        // e.g. "15" -> "15"
        val numericString = resultStr
            .replace("[^0-9.\\-+".toRegex(), "")
            .trim()
        
        if (numericString.isNotEmpty()) {
            _stdDisplay.value = numericString
            _stdPreview.value = ""
        }
    }

    fun loadAiSolutionDirectly(item: HistoryItem) {
        if (item.stepsJson != null) {
            try {
                @Suppress("UNCHECKED_CAST")
                val stepsList = RetrofitClient.moshi.adapter(List::class.java)
                    .fromJson(item.stepsJson) as? List<String>
                
                if (stepsList != null) {
                    _aiSolution.value = MathSolution(
                        expression = item.expression,
                        answer = item.result,
                        steps = stepsList
                    )
                }
            } catch (e: Exception) {
                Log.e("CalculatorVM", "Failed to load cached steps", e)
            }
        }
    }
}
