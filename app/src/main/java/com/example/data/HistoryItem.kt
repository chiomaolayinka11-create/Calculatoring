package com.example.data

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "history_items")
data class HistoryItem(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val type: String, // "std", "ai", "handwritten"
    val expression: String, // The input query or mathematical expression
    val result: String, // The final computed answer
    val stepsJson: String? = null, // JSON-encoded list of solving steps (null for standard calc)
    val timestamp: Long = System.currentTimeMillis()
)
