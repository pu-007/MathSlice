package app.mathslice.mobile.feature

import app.mathslice.mobile.data.intake.SourceInfo

/** Sources that a just-finished import could still delete, plus those that cannot be removed. */
data class DeletePrompt(
    val deletable: List<SourceInfo>,
    val blocked: List<SourceInfo>,
    /** Page count that was imported from these sources. */
    val importedPages: Int
) {
    val total get() = deletable.size + blocked.size
    /** Only sources the provider actually lets us remove are offered. */
    val canOffer get() = deletable.isNotEmpty()
}

/** State of the share/PDF import flow. */
data class IntakeUiState(
    val staging: Boolean = false,
    val prompt: DeletePrompt? = null,
    val deleteError: String? = null
) {
    val visible get() = staging || prompt != null || deleteError != null
}
