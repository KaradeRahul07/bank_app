package com.example.bankstatementai.controller;

import com.example.bankstatementai.dao.TransactionRepository;
import com.example.bankstatementai.model.BankTransaction;
import com.example.bankstatementai.service.LlmService;
import com.example.bankstatementai.service.PdfExtractorService;

import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import java.io.ByteArrayOutputStream;

@RestController
@RequestMapping("/api/statement")
@CrossOrigin(origins = "http://localhost:4200") // For your future Angular app
public class StatementController {

    @Autowired
    private PdfExtractorService pdfExtractorService;

    @Autowired
    private LlmService llmService;

    @Autowired
    private TransactionRepository transactionRepository;

    @PostMapping("/upload")
    public ResponseEntity<?> uploadBankStatement(@RequestParam("file") MultipartFile file,
            @RequestParam("bankName") String bankName) {
        try {
            System.out.println("1. Received File: " + file.getOriginalFilename());

            // 1. Extract and clean layout-preserved text per page
            List<String> pages = pdfExtractorService.extractPages(file);
            String sample = pages.isEmpty() ? "" : pages.get(0);
            System.out.println("2. Extracted " + pages.size() + " page(s). Sample: "
                    + sample.substring(0, Math.min(sample.length(), 100)) + "...");

            // 2. Send page-by-page to Local LLM
            System.out.println("3. Sending to LLM page-by-page...");
            List<BankTransaction> btList = llmService.analyzeStatementPages(pages);

            btList.forEach(t -> t.setBankName(bankName));

            System.out.println("4. AI Processing Complete.");
            return ResponseEntity.ok(btList);

        } catch (Exception e) {
            e.printStackTrace();
            return ResponseEntity.internalServerError().body("Error: " + e.getMessage());
        }
    }

    @PostMapping("/save-all")
    public ResponseEntity<List<BankTransaction>> saveAll(@RequestBody List<BankTransaction> transactions) {
        List<BankTransaction> saved = transactionRepository.saveAll(transactions);
        return ResponseEntity.ok(saved); // Return objects with IDs
    }

    @GetMapping("/fetch")
    public ResponseEntity<List<BankTransaction>> getTransactionsByRange(
            @RequestParam("startDate") @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate start,
            @RequestParam("endDate") @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate end) {

        return ResponseEntity.ok(transactionRepository.findByDateBetweenOrderByDateDesc(start, end));
    }

    @DeleteMapping("/delete-range")
    public ResponseEntity<String> deleteRange(
            @RequestParam("startDate") @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate start,
            @RequestParam("endDate") @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate end) {

        transactionRepository.deleteByDateRange(start, end);
        return ResponseEntity.ok("Cleared records from " + start + " to " + end);
    }

    @GetMapping("/category-trend")
    public ResponseEntity<List<BankTransaction>> getCategoryTrend(
            @RequestParam String category,
            @RequestParam("startDate") @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate start,
            @RequestParam("endDate") @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate end) {

        return ResponseEntity
                .ok(transactionRepository.findByCategoryAndDateBetweenOrderByDateAsc(category, start, end));
    }

    @PostMapping("/unlock")
    public ResponseEntity<byte[]> unlockPdf(
            @RequestParam("file") MultipartFile file,
            @RequestParam("password") String password) {
        try (PDDocument document = Loader.loadPDF(file.getBytes(), password)) {

            // 1. Remove all security/password protection
            document.setAllSecurityToBeRemoved(true);

            // 2. Save the unlocked PDF into a byte array
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            document.save(baos);
            byte[] pdfBytes = baos.toByteArray();

            // 3. Prepare headers to trigger a file download in the browser
            HttpHeaders headers = new HttpHeaders();
            headers.setContentType(MediaType.APPLICATION_PDF);
            headers.setContentDispositionFormData("attachment", "unlocked_" + file.getOriginalFilename());

            return ResponseEntity.ok()
                    .headers(headers)
                    .body(pdfBytes);

        } catch (IOException e) {
            // If password is wrong, PDFBox throws an exception
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(null);
        } catch (Exception e) {
            return ResponseEntity.internalServerError().build();
        }
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<String> deleteTransaction(@PathVariable Long id) {
        try {
            if (transactionRepository.existsById(id)) {
                transactionRepository.deleteById(id);
                return ResponseEntity.ok("Deleted from database.");
            }
            return ResponseEntity.ok("Not found in database, removed from UI only.");
        } catch (Exception e) {
            return ResponseEntity.internalServerError().body("Error: " + e.getMessage());
        }
    }

    @PostMapping("/ai-chat")
public ResponseEntity<Map<String, String>> getAiInsight(
        @RequestParam("startDate") @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate start,
        @RequestParam("endDate") @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate end,
        @RequestBody String userPrompt) { // Accepts the user's custom question

    // 1. Fetch data from Oracle
    List<BankTransaction> data = transactionRepository.findByDateBetweenOrderByDateDesc(start, end);

    // 2. Pre-compute deterministic summary totals in Java so the LLM doesn't miscount
    BigDecimal totalCredits = BigDecimal.ZERO;
    BigDecimal totalDebits = BigDecimal.ZERO;
    Map<String, BigDecimal> debitByCategory = new HashMap<>();
    Map<String, BigDecimal> creditByCategory = new HashMap<>();

    for (BankTransaction t : data) {
        BigDecimal amt = t.getAmount() != null ? BigDecimal.valueOf(t.getAmount()) : BigDecimal.ZERO;
        String category = (t.getCategory() != null && !t.getCategory().isBlank()) ? t.getCategory() : "Other";
        if ("Credit".equalsIgnoreCase(t.getType())) {
            totalCredits = totalCredits.add(amt);
            creditByCategory.merge(category, amt, BigDecimal::add);
        } else if ("Debit".equalsIgnoreCase(t.getType())) {
            totalDebits = totalDebits.add(amt);
            debitByCategory.merge(category, amt, BigDecimal::add);
        }
    }
    BigDecimal netFlow = totalCredits.subtract(totalDebits);

    StringBuilder context = new StringBuilder();
    context.append("SUMMARY (").append(start).append(" to ").append(end).append("):\n");
    context.append(String.format("- Transaction count: %d%n", data.size()));
    context.append(String.format("- Total Credits: %.2f%n", totalCredits.setScale(2, RoundingMode.HALF_UP)));
    context.append(String.format("- Total Debits: %.2f%n", totalDebits.setScale(2, RoundingMode.HALF_UP)));
    context.append(String.format("- Net Flow (Credits - Debits): %.2f%n", netFlow.setScale(2, RoundingMode.HALF_UP)));

    if (!debitByCategory.isEmpty()) {
        context.append("- Debits (spending) by category:\n");
        debitByCategory.entrySet().stream()
                .sorted(Map.Entry.<String, BigDecimal>comparingByValue(Comparator.reverseOrder()))
                .forEach(e -> context.append(String.format("  - %s: %.2f%n",
                        e.getKey(), e.getValue().setScale(2, RoundingMode.HALF_UP))));
    }
    if (!creditByCategory.isEmpty()) {
        context.append("- Credits (income) by category:\n");
        creditByCategory.entrySet().stream()
                .sorted(Map.Entry.<String, BigDecimal>comparingByValue(Comparator.reverseOrder()))
                .forEach(e -> context.append(String.format("  - %s: %.2f%n",
                        e.getKey(), e.getValue().setScale(2, RoundingMode.HALF_UP))));
    }

    context.append("\nTRANSACTIONS:\n");
    for (BankTransaction t : data) {
        String desc = (t.getDescription() != null && !t.getDescription().isBlank())
                ? t.getDescription() + " | "
                : "";
        BigDecimal amt = t.getAmount() != null ? BigDecimal.valueOf(t.getAmount()) : BigDecimal.ZERO;
        context.append(String.format("- %s: %s%s %s %.2f%n",
                t.getDate(), desc, t.getType(), t.getCategory(), amt.setScale(2, RoundingMode.HALF_UP)));
    }

    // 3. Send Context + User Prompt to LLM
    String aiResponse = llmService.askAssistant(context.toString(), userPrompt);

    return ResponseEntity.ok(Collections.singletonMap("response", aiResponse));
}
}