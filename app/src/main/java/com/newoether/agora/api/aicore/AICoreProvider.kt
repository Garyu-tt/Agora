package com.newoether.agora.api.aicore

import com.google.mlkit.genai.common.FeatureStatus
import com.google.mlkit.genai.prompt.Candidate
import com.google.mlkit.genai.prompt.Content
import com.google.mlkit.genai.prompt.GenerateContentRequest
import com.google.mlkit.genai.prompt.Generation
import com.google.mlkit.genai.prompt.ModelPreference
import com.google.mlkit.genai.prompt.ModelReleaseStage
import com.google.mlkit.genai.prompt.SystemInstruction
import com.google.mlkit.genai.prompt.content
import com.google.mlkit.genai.prompt.generationConfig
import com.google.mlkit.genai.prompt.modelConfig
import com.newoether.agora.api.GenerationError
import com.newoether.agora.api.LOCAL_CONTEXT_CAPACITY_ERROR_CODE
import com.newoether.agora.api.LlmProvider
import com.newoether.agora.api.ProviderConfig
import com.newoether.agora.api.StreamEvent
import com.newoether.agora.api.resolveRequest
import com.newoether.agora.model.ChatMessage
import com.newoether.agora.model.Participant
import com.newoether.agora.model.ModelConstants
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Experimental text-only provider. The existing Agora pipeline retains ownership of
 * conversation state and tool execution. No shell execution or model-output tool parsing here.
 */
class AICoreProvider : LlmProvider {
    override val name = PROVIDER_NAME
    override val defaultBaseUrl = ""
    override val nativeTextParsingAuthoritative = true

    private fun client() = Generation.getClient(generationConfig {
        modelConfig = modelConfig {
            releaseStage = ModelReleaseStage.PREVIEW
            preference = ModelPreference.FULL
        }
    })

    override suspend fun fetchModels(apiKey: String, baseUrl: String?): List<String> =
        inferenceLock.withLock {
            val model = client()
            try {
                if (model.checkStatus() == FeatureStatus.AVAILABLE) listOf(MODEL_ID)
                else emptyList()
            } finally {
                model.close()
            }
        }

    override fun generateResponse(
        messages: List<ChatMessage>,
        config: ProviderConfig,
    ): Flow<StreamEvent> = flow {
        val outcome = try {
            require(config.modelId == MODEL_ID || config.modelId == "$PROVIDER_NAME:$MODEL_ID") { "Unknown AICore model configuration" }
            require(config.tools.isNullOrEmpty()) { "AICore R01 supports text only; disable tools" }
            require(!config.codeExecutionEnabled && !config.googleSearchEnabled &&
                !config.openAiWebSearchEnabled) { "AICore R01 does not support hosted tools" }
            require(config.topP == null && config.frequencyPenalty == null &&
                config.presencePenalty == null) { "Unsupported AICore sampling control" }
            val outputLimit = config.maxTokens ?: DEFAULT_OUTPUT_TOKENS
            val inputBudget = inputBudget(config.maxContextWindow, outputLimit)
            require(inputBudget > 0) { "AICore output reservation leaves no room for input" }
            val input = config.copy(maxContextWindow = inputBudget)
                .resolveRequest(messages)
            val turns = input.messages.filter { it.participant != Participant.ERROR }
            require(turns.isNotEmpty() && turns.last().participant == Participant.USER) {
                "AICore requires a final user turn"
            }
            require(turns.none {
                it.id.startsWith(ModelConstants.TOOL_MSG_PREFIX) ||
                    it.id.startsWith(ModelConstants.RESULT_MSG_PREFIX) ||
                    it.toolCall != null || it.segments.orEmpty().any { segment -> segment.type == "tool" }
            }) { "AICore R01 cannot replay tool history" }
            require(!config.includeImages || turns.none { it.images.isNotEmpty() || it.imageArtifacts.isNotEmpty() }) {
                "AICore R01 cannot send image attachments"
            }
            val contents = turns.map { turn ->
                content(if (turn.participant == Participant.USER) Content.Role.USER else Content.Role.MODEL) {
                    text(turn.text)
                }
            }
            inferenceLock.withLock {
                val model = client()
                try {
                    val status = model.checkStatus()
                    if (status != FeatureStatus.AVAILABLE) {
                        StreamEvent.Error(GenerationError.LocalModel(
                            "AICore preview FULL is not ready (status $status). Check AICore and finish the model download."
                        ))
                    } else {
                        require(!config.thinkingEnabled || model.isThinkingModeAvailable()) {
                            "Thinking is not supported by the selected AICore model"
                        }
                        require(input.systemPrompt.isNullOrBlank() || model.isSystemPromptAvailable()) {
                            "System instructions are not supported by the selected AICore model"
                        }
                        val request = GenerateContentRequest.Builder(contents).apply {
                            candidateCount = 1
                            maxOutputTokens = outputLimit
                            temperature = config.temperature
                            enableThinking = config.thinkingEnabled
                            input.systemPrompt?.takeIf { it.isNotBlank() }?.let {
                                systemInstruction = SystemInstruction(it)
                            }
                        }.build()
                        val tokens = model.countTokens(request).totalTokens
                        if (!fitsBudget(tokens, outputLimit, model.getTokenLimit(), config.maxContextWindow)) {
                            StreamEvent.Error(GenerationError.LocalModel(
                                "AICore input/output budget exceeded; compact the conversation or lower Max Tokens.",
                                LOCAL_CONTEXT_CAPACITY_ERROR_CODE,
                            ))
                        } else {
                            val candidate = model.generateContent(request).candidates.singleOrNull()
                            terminalEvent(candidate?.finishReason, candidate?.text.orEmpty())
                        }
                    }
                } finally {
                    model.close()
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: IllegalArgumentException) {
            StreamEvent.Error(GenerationError.RequestFormat(name, e.message ?: "Invalid request"))
        } catch (e: Exception) {
            // AICore enforces foreground use and per-app quota. Never retry or fall back to a
            // cloud provider silently, especially when a background task was rejected.
            StreamEvent.Error(GenerationError.LocalModel(
                "AICore generation failed: ${e.javaClass.simpleName}"
            ))
        }
        emit(outcome)
    }

    companion object {
        const val PROVIDER_NAME = "Android AICore"
        const val MODEL_ID = "aicore-preview-full"
        internal const val CONTEXT_BUDGET = 4096
        internal const val DEFAULT_OUTPUT_TOKENS = 256
        internal const val MAX_INPUT_TOKENS_EXCLUSIVE = 4000
        private val inferenceLock = Mutex()

        // Reserve output before the shared context resolver trims old messages.
        internal fun inputBudget(configuredLimit: Int, output: Int): Int {
            if (configuredLimit <= 0 || output <= 0) return 0
            return minOf(MAX_INPUT_TOKENS_EXCLUSIVE - 1,
                minOf(configuredLimit, CONTEXT_BUDGET) - output).coerceAtLeast(0)
        }

        internal fun fitsBudget(input: Int, output: Int, modelLimit: Int, configuredLimit: Int): Boolean =
            input in 1 until MAX_INPUT_TOKENS_EXCLUSIVE && output > 0 && modelLimit > 0 && configuredLimit > 0 &&
                input.toLong() + output <= minOf(
                    modelLimit, configuredLimit, CONTEXT_BUDGET
                ).toLong()

        internal fun terminalEvent(reason: Int?, text: String): StreamEvent = when {
            reason == Candidate.FinishReason.MAX_TOKENS ->
                StreamEvent.Error(GenerationError.OutputTruncated(PROVIDER_NAME, "MAX_TOKENS"))
            reason != Candidate.FinishReason.STOP || text.isBlank() ->
                StreamEvent.Error(GenerationError.IncompleteStream(PROVIDER_NAME, reason?.toString(), false, text.isNotBlank()))
            else -> StreamEvent.TextChunk(text)
        }
    }
}
