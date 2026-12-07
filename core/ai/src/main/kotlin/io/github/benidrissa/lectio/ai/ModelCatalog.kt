package io.github.benidrissa.lectio.ai

import io.github.benidrissa.lectio.model.AiModelInfo

/** A model offered for download: what the contract shows, plus where it comes from. */
internal data class CatalogEntry(
    val info: AiModelInfo,
    val url: String,
    /** Size of the engine's working memory in tokens (prompt and answer together); null leaves the model's own default. */
    val contextTokens: Int?,
)

/**
 * Open models in LiteRT-LM's format, from Google's `litert-community` on Hugging Face. Both repositories are public (not gated), both
 * licensed Apache 2.0; the URLs and exact sizes were checked against the server (HEAD requests, Range requests and the first bytes).
 */
internal object ModelCatalog {
    const val GEMMA_ID = "gemma-4-e2b"
    const val QWEN_ID = "qwen2.5-1.5b"

    /** Id of a model the person picked from a file: it is not in the catalogue. */
    const val IMPORTED_ID = "imported"

    private const val GEMMA_URL =
        "https://huggingface.co/litert-community/gemma-4-E2B-it-litert-lm/resolve/main/gemma-4-E2B-it.litertlm"
    private const val QWEN_URL =
        "https://huggingface.co/litert-community/Qwen2.5-1.5B-Instruct/resolve/main/" +
            "Qwen2.5-1.5B-Instruct_multi-prefill-seq_q8_ekv4096.litertlm"

    // Exact sizes served by Hugging Face when this was written.
    private const val GEMMA_BYTES = 2_588_147_712L
    private const val QWEN_BYTES = 1_597_922_856L

    fun build(texts: AiTexts): List<CatalogEntry> =
        listOf(
            CatalogEntry(
                info =
                    AiModelInfo(
                        id = GEMMA_ID,
                        name = texts.get(R.string.ai_model_gemma_name),
                        sizeBytes = GEMMA_BYTES,
                        license = texts.get(R.string.ai_license_apache),
                        note = texts.get(R.string.ai_model_gemma_note),
                        minRamGb = 8,
                    ),
                url = GEMMA_URL,
                // The file supports far more; 8192 tokens covers a long section and its answer without a large working memory.
                contextTokens = 8192,
            ),
            CatalogEntry(
                info =
                    AiModelInfo(
                        id = QWEN_ID,
                        name = texts.get(R.string.ai_model_qwen_name),
                        sizeBytes = QWEN_BYTES,
                        license = texts.get(R.string.ai_license_apache),
                        note = texts.get(R.string.ai_model_qwen_note),
                        minRamGb = 6,
                    ),
                url = QWEN_URL,
                // This build was exported with a 4096-token working memory: it cannot be raised.
                contextTokens = 4096,
            ),
        )
}
