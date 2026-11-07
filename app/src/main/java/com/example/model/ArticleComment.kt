package com.example.model

import com.google.firebase.Timestamp
import com.google.firebase.firestore.DocumentId
import com.google.firebase.firestore.ServerTimestamp
import java.io.Serializable

data class ArticleComment(
    @DocumentId val id: String = "",
    val articleId: String = "",
    val articleTitle: String = "",
    val userName: String = "Local Resident",
    val userEmail: String = "",
    val userId: String = "",
    val commentText: String = "",
    @ServerTimestamp val createdAt: Timestamp? = null
) : Serializable {
    val createdAtMillis: Long
        get() = createdAt?.seconds?.times(1000) ?: System.currentTimeMillis()
}
