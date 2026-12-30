package com.example.bankstatementai.service;

import com.example.bankstatementai.model.BankTransaction;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.Stream;

@Service
public class LlmService {

    private static final List<String> ALLOWED_TYPES = List.of("Credit", "Debit");
    private static final List<String> ALLOWED_CATEGORIES = List.of(
            "Salary", "Food", "CC Payment", "Investment", "Shopping", "Transfer", "Health", "Other");
    private static final BigDecimal BALANCE_TOLERANCE = new BigDecimal("0.02");

    private final HttpClient httpClient;
    private final ObjectMapper objectMapper;
    private final String baseUrl;
    private final String model;
    private final boolean enableThinking;
    private final boolean logStream;
    private final Duration requestTimeout;
    private final Map<String, Object> transactionResponseFormat;

    public LlmService(
            @Value("${llm.base-url:http://localhost:1235/v1}") String baseUrl,
            @Value("${llm.model:qwen3.5-9b}") String model,
            @Value("${llm.enable-thinking:false}") boolean enableThinking,
            @Value("${llm.log-stream:true}") boolean logStream,
            @Value("${llm.timeout-seconds:300}") long timeoutSeconds) {
        this.baseUrl = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
        this.model = model;
        this.enableThinking = enableThinking;
        this.logStream = logStream;
        this.requestTimeout = Duration.ofSeconds(Math.max(30, timeoutSeconds));
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(5))
                .build();
        this.objectMapper = new ObjectMapper();
        this.objectMapper.registerModule(new JavaTimeModule());
        this.objectMapper.disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
        this.transactionResponseFormat = buildTransactionResponseFormat();
    }

    public List<BankTransaction> analyzeStatement(String cleanedText) {
        if (cleanedText == null || cleanedText.isBlank()) {
            return List.of();
        }
        return analyzeStatementPages(List.of(cleanedText));
    }

    public List<BankTransaction> analyzeStatementPages(List<String> pages) {
        if (pages == null || pages.isEmpty()) {
            return List.of();
        }

        // Fast fail if LM Studio is down or the configured model isn't loaded
        checkServerHealth();

        List<ExtractedTransaction> allExtracted = new ArrayList<>();
        for (int i = 0; i < pages.size(); i++) {
            String pageText = pages.get(i);
            if (pageText == null || pageText.isBlank()) {
                continue;
            }
            int pageNumber = i + 1;
            System.out.println("[LLM] Analyzing page " + pageNumber + " of " + pages.size()
                    + " (" + pageText.length() + " chars)...");
            List<ExtractedTransaction> pageTransactions = extractTransactionsFromPage(pageText, pageNumber);
            System.out
                    .println("[LLM] Page " + pageNumber + " extracted " + pageTransactions.size() + " transaction(s).");
            allExtracted.addAll(pageTransactions);
        }

        List<ExtractedTransaction> verified = verifyTypesWithBalance(allExtracted);
        List<BankTransaction> result = verified.stream()
                .map(this::toBankTransaction)
                .toList();
        System.out.println("[LLM] Complete — total transactions: " + result.size());
        return result;
    }

    /**
     * Quick pre-flight check against /models so we fail fast if LM Studio isn't
     * running
     * or warn immediately if the configured model ID doesn't match a loaded model.
     */
    private void checkServerHealth() {
        String modelsUrl = baseUrl + "/models";
        try {
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(modelsUrl))
                    .timeout(Duration.ofSeconds(10))
                    .GET()
                    .build();

            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() >= 400) {
                throw new RuntimeException(
                        "HTTP " + response.statusCode() + " from " + modelsUrl + ": " + response.body());
            }

            JsonNode data = objectMapper.readTree(response.body()).path("data");
            List<String> availableModels = new ArrayList<>();
            if (data.isArray()) {
                for (JsonNode item : data) {
                    String id = item.path("id").asText("");
                    if (!id.isBlank()) {
                        availableModels.add(id);
                    }
                }
            }

            if (availableModels.isEmpty()) {
                System.out.println("[LLM WARNING] Server is up at " + baseUrl
                        + ", but /models returned no loaded models.");
            } else if (!availableModels.contains(model)) {
                System.out.println("[LLM WARNING] Configured model '" + model
                        + "' not found in /models: " + availableModels
                        + ". LM Studio may fail or auto-select another model.");
            } else {
                System.out.println("[LLM] Health check OK — model '" + model + "' is available at " + baseUrl);
            }
        } catch (Exception e) {
            throw new RuntimeException(
                    "Cannot reach LM Studio at " + modelsUrl + ". Ensure the local server is running. ("
                            + e.getMessage() + ")",
                    e);
        }
    }

    private List<ExtractedTransaction> extractTransactionsFromPage(String pageText, int pageNumber) {
        String systemPrompt = enableThinking
                ? "You are a precise bank transaction extraction engine. Return only valid JSON matching the schema."
                : "You are a precise bank transaction extraction engine. Respond directly with JSON matching the schema — no internal reasoning loops or extra commentary.";

        String userPrompt = """
                Extract bank transactions from pipe-separated PDF statement text into the required JSON schema. Empty cells between `|` preserve column alignment (e.g., DEPOSITS vs WITHDRAWALS).

                RULES:
                - Return all valid transactions in "transactions". Skip headers, totals, metadata, and B/F or opening/closing balance lines.
                - date: "YYYY-MM-DD" (convert dd-MM-yyyy).
                - description: cleaned counterparty/merchant name (strip UPI/NEFT codes, slashes, extra spaces).
                - type: "Credit" for DEPOSITS/CREDIT column, "Debit" for WITHDRAWALS/DEBIT column.
                - amount: positive number, max 2 decimals, no commas.
                - balance: running balance on that row as a number (no commas), or null if absent.
                - category: one of ["Salary", "Food", "CC Payment", "Investment", "Shopping", "Transfer", "Health", "Other"].

                Example:
                DATE | MODE | PARTICULARS | DEPOSITS | WITHDRAWALS | BALANCE
                02-05-2026 | | SWIGGY INSTAMART UPI/SWIGGY/ICICI | | 230.00 | 34,858.20
                -> {"transactions":[{"date":"2026-05-02","description":"SWIGGY INSTAMART","type":"Debit","amount":230.00,"balance":34858.20,"category":"Food"}]}

                DATA:
                """
                + pageText;

        try {
            StreamResult streamResult = streamChatCompletion(
                    "page-" + pageNumber, systemPrompt, userPrompt, transactionResponseFormat);
            String aiJsonString = streamResult.content();

            if (aiJsonString.isBlank()) {
                if ("length".equals(streamResult.finishReason())) {
                    throw new RuntimeException(
                            "LLM hit token limit (finish_reason=length) before producing JSON output"
                                    + (streamResult.sawReasoning()
                                            ? " — model spent all tokens in thinking mode. Disable thinking in LM Studio's Prompt Template ({%- set enable_thinking = false %}) and reload."
                                            : " — increase context/max tokens or use a smaller page."));
                }
                throw new RuntimeException(
                        "LLM returned empty JSON content (finish_reason=" + streamResult.finishReason() + ")");
            }

            JsonNode payload = objectMapper.readTree(aiJsonString);
            JsonNode transactionsNode = payload.path("transactions");
            if (!transactionsNode.isArray()) {
                throw new RuntimeException("Response JSON missing 'transactions' array");
            }

            return objectMapper.convertValue(
                    transactionsNode, new TypeReference<List<ExtractedTransaction>>() {
                    });

        } catch (Exception e) {
            throw new RuntimeException(
                    "Failed to analyze bank statement page " + pageNumber + " via LLM: " + e.getMessage(), e);
        }
    }

    /**
     * Streams an OpenAI-compatible SSE response from LM Studio so the console
     * immediately
     * shows TTFT, live thinking/output tokens, speed, and finish_reason.
     */
    private StreamResult streamChatCompletion(
            String label,
            String systemPrompt,
            String userPrompt,
            Map<String, Object> responseFormat) throws Exception {

        Map<String, Object> requestBody = new LinkedHashMap<>();
        requestBody.put("model", model);
        requestBody.put("messages", List.of(
                Map.of("role", "system", "content", systemPrompt),
                Map.of("role", "user", "content", userPrompt)));
        requestBody.put("temperature", 0.0);
        requestBody.put("stream", true);
        if (responseFormat != null) {
            requestBody.put("response_format", responseFormat);
        }
        if (!enableThinking) {
            requestBody.put("chat_template_kwargs", Map.of("enable_thinking", false));
        }

        String jsonPayload = objectMapper.writeValueAsString(requestBody);
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(baseUrl + "/chat/completions"))
                .header("Content-Type", "application/json")
                .header("Accept", "text/event-stream")
                .timeout(requestTimeout)
                .POST(HttpRequest.BodyPublishers.ofString(jsonPayload))
                .build();

        System.out.println("[LLM:" + label + "] Sending request -> model=" + model
                + ", promptChars=" + (systemPrompt.length() + userPrompt.length())
                + ", enableThinking=" + enableThinking
                + ", stream=true");

        long startNanos = System.nanoTime();
        HttpResponse<Stream<String>> response = httpClient.send(request, HttpResponse.BodyHandlers.ofLines());

        if (response.statusCode() >= 400) {
            String errorBody;
            try (Stream<String> lines = response.body()) {
                errorBody = lines.collect(Collectors.joining("\n"));
            }
            throw new RuntimeException("LM Studio HTTP " + response.statusCode() + ": " + errorBody);
        }

        StringBuilder contentBuilder = new StringBuilder();
        long firstTokenNanos = -1L;
        long lastHeartbeatNanos = startNanos;
        int chunks = 0;
        boolean sawReasoning = false;
        String activeSection = "";
        String finishReason = null;
        Integer completionTokens = null;

        try (Stream<String> lines = response.body()) {
            var iterator = lines.iterator();
            while (iterator.hasNext()) {
                String line = iterator.next();
                if (!line.startsWith("data:")) {
                    continue;
                }
                String data = line.substring(5).trim();
                if (data.isEmpty() || "[DONE]".equals(data)) {
                    break;
                }

                JsonNode chunk = objectMapper.readTree(data);
                if (chunk.has("error")) {
                    throw new RuntimeException("LM Studio stream error: " + chunk.path("error").toString());
                }

                JsonNode choice = chunk.path("choices").path(0);
                JsonNode delta = choice.path("delta");
                String reasoningDelta = delta.hasNonNull("reasoning_content")
                        ? delta.path("reasoning_content").asText("")
                        : "";
                String contentDelta = delta.hasNonNull("content")
                        ? delta.path("content").asText("")
                        : "";

                if (!reasoningDelta.isEmpty() || !contentDelta.isEmpty()) {
                    if (!reasoningDelta.isEmpty()) {
                        sawReasoning = true;
                    }
                    long now = System.nanoTime();
                    if (firstTokenNanos == -1L) {
                        firstTokenNanos = now;
                        String kind = !reasoningDelta.isEmpty() ? "reasoning" : "content";
                        System.out.printf("[LLM:%s] First token after %.2fs (%s)%n",
                                label, (firstTokenNanos - startNanos) / 1e9, kind);
                    }
                    chunks++;

                    if (logStream) {
                        if (!reasoningDelta.isEmpty()) {
                            if (!"THINK".equals(activeSection)) {
                                if (!activeSection.isEmpty()) {
                                    System.out.println();
                                }
                                System.out.print("[LLM:" + label + " THINK] ");
                                activeSection = "THINK";
                            }
                            System.out.print(reasoningDelta);
                            System.out.flush();
                        }
                        if (!contentDelta.isEmpty()) {
                            if (!"OUT".equals(activeSection)) {
                                if (!activeSection.isEmpty()) {
                                    System.out.println();
                                }
                                System.out.print("[LLM:" + label + " OUT] ");
                                activeSection = "OUT";
                            }
                            System.out.print(contentDelta);
                            System.out.flush();
                        }
                    } else if ((now - lastHeartbeatNanos) >= 2_000_000_000L) {
                        lastHeartbeatNanos = now;
                        System.out.printf("[LLM:%s] Streaming... %d chunks (%.1fs)%n",
                                label, chunks, (now - startNanos) / 1e9);
                    }

                    contentBuilder.append(contentDelta);
                }

                JsonNode finishNode = choice.path("finish_reason");
                if (!finishNode.isMissingNode() && !finishNode.isNull()) {
                    finishReason = finishNode.asText();
                }

                JsonNode usageNode = chunk.path("usage");
                if (usageNode.hasNonNull("completion_tokens")) {
                    completionTokens = usageNode.path("completion_tokens").asInt();
                }
            }
        }

        if (logStream && !activeSection.isEmpty()) {
            System.out.println();
        }

        double totalSec = (System.nanoTime() - startNanos) / 1e9;
        double ttftSec = firstTokenNanos > 0 ? (firstTokenNanos - startNanos) / 1e9 : -1.0;
        double rate = totalSec > 0 ? (completionTokens != null ? completionTokens : chunks) / totalSec : 0.0;
        String unit = completionTokens != null ? "tokens" : "chunks";
        int count = completionTokens != null ? completionTokens : chunks;

        System.out.printf("[LLM:%s] Done in %.2fs | TTFT: %s | %d %s (%.1f %s/s) | finish_reason=%s%n",
                label,
                totalSec,
                ttftSec >= 0 ? String.format("%.2fs", ttftSec) : "n/a",
                count, unit, rate, unit,
                finishReason != null ? finishReason : "unknown");

        if ("length".equals(finishReason)) {
            System.out.println("[LLM WARNING] Output hit token limit (finish_reason=length). "
                    + "Response may be truncated — try disabling thinking or increasing context/max tokens.");
        }
        if (!enableThinking && sawReasoning) {
            System.out.println("[LLM WARNING] Model emitted reasoning tokens despite enableThinking=false. "
                    + "LM Studio likely ignored chat_template_kwargs — add {%- set enable_thinking = false %} "
                    + "at the top of the model's Jinja Prompt Template and reload.");
        }

        return new StreamResult(
                stripThinkBlocks(contentBuilder.toString()),
                finishReason != null ? finishReason : "unknown",
                sawReasoning);
    }

    private record StreamResult(String content, String finishReason, boolean sawReasoning) {
    }

    /**
     * Verifies and corrects Debit/Credit classification using consecutive running
     * balances.
     * Supports both chronological (oldest-first) and reverse-chronological
     * (newest-first) statements.
     */
    private List<ExtractedTransaction> verifyTypesWithBalance(List<ExtractedTransaction> transactions) {
        if (transactions.size() < 2) {
            return transactions.stream()
                    .map(tx -> new ExtractedTransaction(
                            tx.date(),
                            tx.description(),
                            tx.type(),
                            normalizeAmount(tx.amount()),
                            tx.balance(),
                            tx.category()))
                    .toList();
        }

        int ascendingCount = 0;
        int descendingCount = 0;
        for (int i = 1; i < transactions.size(); i++) {
            LocalDate prev = transactions.get(i - 1).date();
            LocalDate curr = transactions.get(i).date();
            if (prev != null && curr != null) {
                if (curr.isAfter(prev)) {
                    ascendingCount++;
                } else if (curr.isBefore(prev)) {
                    descendingCount++;
                }
            }
        }
        boolean descending = descendingCount > ascendingCount;

        List<ExtractedTransaction> ordered = new ArrayList<>(transactions);
        if (descending) {
            Collections.reverse(ordered);
        }

        List<ExtractedTransaction> verified = new ArrayList<>(ordered.size());
        BigDecimal prevBalance = null;
        int corrections = 0;

        for (ExtractedTransaction tx : ordered) {
            BigDecimal amount = normalizeAmount(tx.amount());
            String resolvedType = tx.type();

            if (prevBalance != null
                    && tx.balance() != null
                    && amount != null
                    && amount.compareTo(BigDecimal.ZERO) > 0) {
                BigDecimal delta = tx.balance().subtract(prevBalance);
                if (delta.subtract(amount).abs().compareTo(BALANCE_TOLERANCE) <= 0) {
                    resolvedType = "Credit";
                } else if (delta.add(amount).abs().compareTo(BALANCE_TOLERANCE) <= 0) {
                    resolvedType = "Debit";
                }

                if (tx.type() != null && !tx.type().equals(resolvedType)) {
                    corrections++;
                    System.out.println("Balance check corrected " + tx.date() + " (" + tx.description()
                            + "): " + tx.type() + " -> " + resolvedType);
                }
            }

            verified.add(new ExtractedTransaction(
                    tx.date(), tx.description(), resolvedType, amount, tx.balance(), tx.category()));
            prevBalance = tx.balance();
        }

        if (corrections > 0) {
            System.out.println("Total Debit/Credit corrections via balance check: " + corrections);
        }
        if (descending) {
            Collections.reverse(verified);
        }
        return verified;
    }

    private BigDecimal normalizeAmount(BigDecimal amount) {
        if (amount == null) {
            return null;
        }
        return amount.abs().setScale(2, RoundingMode.HALF_UP);
    }

    private Map<String, Object> buildTransactionResponseFormat() {
        Map<String, Object> itemProperties = new LinkedHashMap<>();
        itemProperties.put("date", Map.of("type", "string"));
        itemProperties.put("description", Map.of("type", "string"));
        itemProperties.put("amount", Map.of("type", "number"));
        itemProperties.put("balance", Map.of("type", List.of("number", "null")));
        itemProperties.put("type", Map.of("type", "string", "enum", ALLOWED_TYPES));
        itemProperties.put("category", Map.of("type", "string", "enum", ALLOWED_CATEGORIES));

        Map<String, Object> transactionItemSchema = new LinkedHashMap<>();
        transactionItemSchema.put("type", "object");
        transactionItemSchema.put("properties", itemProperties);
        transactionItemSchema.put("required", List.of("date", "description", "amount", "balance", "type", "category"));
        transactionItemSchema.put("additionalProperties", false);

        Map<String, Object> rootSchema = new LinkedHashMap<>();
        rootSchema.put("type", "object");
        rootSchema.put("properties", Map.of(
                "transactions", Map.of(
                        "type", "array",
                        "items", transactionItemSchema)));
        rootSchema.put("required", List.of("transactions"));
        rootSchema.put("additionalProperties", false);

        return Map.of(
                "type", "json_schema",
                "json_schema", Map.of(
                        "name", "bank_transactions",
                        "strict", true,
                        "schema", rootSchema));
    }

    private BankTransaction toBankTransaction(ExtractedTransaction dto) {
        BankTransaction tx = new BankTransaction();
        tx.setDate(dto.date());
        tx.setDescription(dto.description());
        tx.setType(dto.type());
        tx.setAmount(dto.amount() != null ? dto.amount().doubleValue() : null);
        tx.setCategory(dto.category());
        return tx;
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record ExtractedTransaction(
            LocalDate date,
            String description,
            String type,
            BigDecimal amount,
            BigDecimal balance,
            String category) {
    }

    public String askAssistant(String context, String question) {
        String systemPrompt = enableThinking
                ? "You are a helpful financial assistant."
                : "You are a helpful financial assistant. Answer directly and concisely without internal reasoning loops.";

        String userPrompt = String.format(
                """
                        Below is a pre-computed summary and a list of the user's bank transactions.
                        Use the pre-computed summary totals for any arithmetic, counts, or category totals rather than re-summing manually.

                        TRANSACTION DATA:
                        %s

                        USER QUESTION:
                        %s

                        Please provide a clear, concise, and professional answer.
                        """,
                context, question);

        try {
            checkServerHealth();
            StreamResult result = streamChatCompletion("assistant", systemPrompt, userPrompt, null);
            if (result.content().isBlank() && "length".equals(result.finishReason())) {
                return "Error: AI hit token limit before producing an answer"
                        + (result.sawReasoning()
                                ? " (still in thinking mode — disable thinking in LM Studio)."
                                : ".");
            }
            return result.content();
        } catch (Exception e) {
            e.printStackTrace();
            return "Error: Could not reach the AI assistant. Ensure LM Studio is running. (" + e.getMessage() + ")";
        }
    }

    private String stripThinkBlocks(String text) {
        if (text == null) {
            return "";
        }
        return text.replaceAll("(?s)<think>.*?</think>", "").trim();
    }
}