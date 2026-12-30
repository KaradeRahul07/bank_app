package com.example.bankstatementai.dao;

import java.time.LocalDate;
import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import com.example.bankstatementai.model.BankTransaction;

public interface TransactionRepository extends JpaRepository<BankTransaction, Long> {

    List<BankTransaction> findByDateBetweenOrderByDateDesc(LocalDate startDate, LocalDate endDate);

    @Modifying
    @Transactional
    @Query("DELETE FROM BankTransaction t WHERE t.date BETWEEN :start AND :end")
    void deleteByDateRange(@Param("start") LocalDate start, @Param("end") LocalDate end);

    List<BankTransaction> findByCategoryAndDateBetweenOrderByDateAsc(
        String category, LocalDate start, LocalDate end);

}