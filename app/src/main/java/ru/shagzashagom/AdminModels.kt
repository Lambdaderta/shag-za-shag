package ru.shagzashagom

enum class SpecialistStatus(val label: String) {
    PENDING("Требуется проверка"), ACTIVE("Активен"), SUSPENDED("Доступ приостановлен")
}

enum class ApplicationStatus(val label: String) {
    PENDING("На рассмотрении"), APPROVED("Одобрена"), REJECTED("Отклонена"),
    MORE_INFORMATION("Требуется дополнительная информация")
}

data class SpecialistApplication(
    val id: String,
    val name: String,
    val login: String,
    val contact: String,
    val specialty: String,
    val education: String,
    val notes: String,
    val document: String,
    val status: ApplicationStatus = ApplicationStatus.PENDING,
    val feedback: String = "",
    val activated: Boolean = false,
    val codeExpires: Long? = null,
)

data class ApplicationProgress(val status: ApplicationStatus, val feedback: String, val activated: Boolean)
data class SpecialistAccount(val key: String, val login: String?, val name: String, val status: SpecialistStatus)
data class AdminAction(val id: String, val actor: String, val text: String, val timestamp: Long)

enum class Publication(val label: String) {
    DRAFT("Черновик"), PUBLISHED("Опубликовано"), WITHDRAWN("Снято с публикации")
}

data class Conversation(val patientId: String, val representative: String? = null)
data class ChatContact(val conversation: Conversation, val name: String)
