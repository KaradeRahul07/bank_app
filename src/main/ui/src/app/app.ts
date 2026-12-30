import { Component } from '@angular/core';
import { CommonModule } from '@angular/common';
import { HttpClient } from '@angular/common/http';
import { FormsModule } from '@angular/forms'; // 👈 IMPORTANT for editing
import { BaseChartDirective } from 'ng2-charts'; // 👈 Add this
import { ChartConfiguration, ChartData, ChartType } from 'chart.js';

// Define the structure of your transaction
interface Transaction {
  id?: number;
  amount: number;
  category: string;
  date: string;
  type: string;
  bankName: string;
  isEditing?: boolean; // UI helper property
}

@Component({
  selector: 'app-root',
  standalone: true,
  imports: [CommonModule, FormsModule, BaseChartDirective], // 👈 Add FormsModule here
  templateUrl: './app.html',
  styleUrl: './app.css',
})
export class App {
  selectedFile: File | null = null;
  transactions: Transaction[] = []; // 👈 Store the list here
  loading = false;
  selectedMonth: number = new Date().getMonth() + 1; // Default to current month
  selectedYear: number = new Date().getFullYear();
  activeTab: 'transactions' | 'analytics' | 'trends' | 'aianalysys' = 'transactions';
  pdfPassword: string = '';
  showPassword: boolean = false;
  bankName: string = 'ICICI';
  trendTotal: number = 0;
  trendAverage: number = 0;
  toast: { message: string; type: 'success' | 'error' | 'info' } | null = null;
  private toastTimer: any = null;
  copiedAiResponse: boolean = false;
  hasTrendRun: boolean = false;

  aiQuickPrompts: string[] = [
    'Summarize my spending habits and suggest where I can save money.',
    'List my top 5 largest expenses and flag any unusual charges.',
    'Compare my income vs expenses and estimate my monthly savings rate.',
    'Break down my recurring bills, EMIs, and subscriptions.'
  ];

  years: number[] = [2024, 2025, 2026];
  months = [
    { val: 1, name: 'Jan' }, { val: 2, name: 'Feb' }, { val: 3, name: 'Mar' },
    { val: 4, name: 'Apr' }, { val: 5, name: 'May' }, { val: 6, name: 'Jun' },
    { val: 7, name: 'Jul' }, { val: 8, name: 'Aug' }, { val: 9, name: 'Sep' },
    { val: 10, name: 'Oct' }, { val: 11, name: 'Nov' }, { val: 12, name: 'Dec' }
  ];
  trendMonthStart = 1; trendYearStart = 2025;
  trendMonthEnd = 12; trendYearEnd = 2025;
  trendCategory = 'Food & Dining';
  totalIncome = 0;
  totalExpense = 0;
  categorySummary: { name: string, total: number, percent: number }[] = [];
  summaryChartType: ChartType = 'pie';
  aiTabStart = '2025-10-01';
  aiTabEnd = '2025-10-31';
  userQuestion: string = "Summarize my spending habits and suggest where I can save money.";
  aiInsightResponse: string = "";
  isAiThinking = false;

  availableCategories: string[] = [
    'Salary', 'Food', 'Groceries', 'Utilities', 'Shopping', 'Investment ', 'Broadband', 'Clinic & Medicine',
    'Travel', 'Entertainment', 'Family', 'Bank Transfer', 'Insurance MF', 'Recharge', 'Tax', 'Insurance Premium',
    'Interest', 'CC Payment', 'Home EMI', 'Maintainence', 'Other'
  ];

  sortColumn: string = '';
  sortDirection: 'asc' | 'desc' = 'asc';

  // Palette helpers
  private readonly incomePalette = ['#10b981', '#059669', '#34d399', '#6ee7b7', '#047857', '#a7f3d0', '#14b8a6'];
  private readonly expensePalette = ['#6366f1', '#f43f5e', '#f59e0b', '#0ea5e9', '#8b5cf6', '#ec4899', '#14b8a6', '#f97316', '#64748b', '#ef4444'];

  private readonly inrFormatter = new Intl.NumberFormat('en-IN', {
    style: 'currency',
    currency: 'INR',
    maximumFractionDigits: 0
  });

  // 2. Options for Pie (No Axes)
  public pieOptions: ChartConfiguration['options'] = {
    responsive: true,
    maintainAspectRatio: false,
    plugins: {
      legend: {
        position: 'bottom',
        labels: {
          usePointStyle: true,
          pointStyle: 'circle',
          padding: 16,
          color: '#475569',
          font: { family: 'Inter, sans-serif', size: 12, weight: 500 }
        }
      },
      tooltip: {
        backgroundColor: '#0f172a',
        titleColor: '#f8fafc',
        bodyColor: '#e2e8f0',
        padding: 12,
        cornerRadius: 8,
        callbacks: {
          label: (ctx) => {
            const val = Number(ctx.raw || 0);
            const dataArr = (ctx.dataset.data as number[]) || [];
            const sum = dataArr.reduce((acc, n) => acc + Number(n || 0), 0);
            const pct = sum > 0 ? ((val / sum) * 100).toFixed(1) : '0.0';
            return ` ${ctx.label}: ${this.inrFormatter.format(val)} (${pct}%)`;
          }
        }
      }
    }
  };

  // 3. Options for Bar/Line (With Axes)
  public barOptions: ChartConfiguration['options'] = {
    responsive: true,
    maintainAspectRatio: false,
    plugins: {
      legend: { display: false },
      tooltip: {
        backgroundColor: '#0f172a',
        padding: 12,
        cornerRadius: 8,
        callbacks: {
          label: (ctx) => ` ${this.inrFormatter.format(Number(ctx.raw || 0))}`
        }
      }
    },
    scales: {
      y: {
        beginAtZero: true,
        border: { display: false },
        grid: { color: '#edf2f7' },
        ticks: {
          color: '#64748b',
          font: { family: 'Inter, sans-serif', size: 11 },
          callback: (v) => '₹' + Number(v).toLocaleString('en-IN')
        }
      },
      x: {
        border: { display: false },
        grid: { display: false },
        ticks: {
          color: '#475569',
          font: { family: 'Inter, sans-serif', size: 11 }
        }
      }
    }
  };

  public incomePieData: ChartData<'pie'> = { labels: [], datasets: [] };
  public expensePieData: ChartData<'pie'> = { labels: [], datasets: [] };

  hoveredChart: 'income' | 'expense' | null = null;


  public trendChartData: ChartData<'bar'> = { labels: [], datasets: [] };

  public trendChartOptions: ChartConfiguration['options'] = {
    responsive: true,
    maintainAspectRatio: false,
    plugins: {
      legend: {
        display: true,
        position: 'top',
        align: 'end',
        labels: {
          usePointStyle: true,
          pointStyle: 'circle',
          padding: 18,
          color: '#475569',
          font: { family: 'Inter, sans-serif', size: 12, weight: 500 }
        }
      },
      tooltip: {
        mode: 'index',
        intersect: false,
        backgroundColor: '#0f172a',
        titleColor: '#f8fafc',
        bodyColor: '#e2e8f0',
        padding: 12,
        cornerRadius: 8,
        callbacks: {
          label: (ctx) => ` ${ctx.dataset.label}: ${this.inrFormatter.format(Number(ctx.raw || 0))}`
        }
      }
    },
    scales: {
      x: {
        stacked: false,
        border: { display: false },
        grid: { display: false },
        ticks: {
          color: '#475569',
          font: { family: 'Inter, sans-serif', size: 12 }
        }
      },
      y: {
        beginAtZero: true,
        border: { display: false },
        grid: { color: '#edf2f7' },
        ticks: {
          color: '#64748b',
          font: { family: 'Inter, sans-serif', size: 11 },
          callback: (value) => '₹' + Number(value).toLocaleString('en-IN')
        }
      }
    }
  };

  trendTotalInflow: number = 0;
  trendTotalOutflow: number = 0;

  // New Average variables
  avgInflow: number = 0;
  avgOutflow: number = 0;

  constructor(private http: HttpClient) { }

  get currentOptions() {
    return this.summaryChartType === 'pie' ? this.pieOptions : this.barOptions;
  }

  toggleChartType(type: ChartType) {
    this.summaryChartType = type;
    // No need to recalculate data, ng2-charts will re-render automatically
  }

  showToast(message: string, type: 'success' | 'error' | 'info' = 'info') {
    this.toast = { message, type };
    if (this.toastTimer) clearTimeout(this.toastTimer);
    this.toastTimer = setTimeout(() => {
      this.toast = null;
    }, 3800);
  }

  dismissToast() {
    this.toast = null;
    if (this.toastTimer) clearTimeout(this.toastTimer);
  }

  get savingsRate(): number {
    if (this.totalIncome <= 0) return 0;
    return ((this.totalIncome - this.totalExpense) / this.totalIncome) * 100;
  }

  get netBalance(): number {
    return this.totalIncome - this.totalExpense;
  }

  get currentMonthLabel(): string {
    const found = this.months.find(m => m.val === Number(this.selectedMonth));
    return found ? `${found.name} ${this.selectedYear}` : `${this.selectedMonth}/${this.selectedYear}`;
  }

  formatFileSize(bytes: number): string {
    if (bytes < 1024) return `${bytes} B`;
    if (bytes < 1024 * 1024) return `${(bytes / 1024).toFixed(1)} KB`;
    return `${(bytes / (1024 * 1024)).toFixed(1)} MB`;
  }

  clearSelectedFile(fileInput?: HTMLInputElement) {
    this.selectedFile = null;
    if (fileInput) fileInput.value = '';
  }

  applyQuickPrompt(prompt: string) {
    this.userQuestion = prompt;
  }

  copyAiResponse() {
    if (!this.aiInsightResponse || !navigator?.clipboard) return;
    navigator.clipboard.writeText(this.aiInsightResponse).then(() => {
      this.copiedAiResponse = true;
      this.showToast('AI insight copied to clipboard.', 'success');
      setTimeout(() => (this.copiedAiResponse = false), 2000);
    });
  }

  getCategoryColor(index: number): string {
    return this.expensePalette[index % this.expensePalette.length];
  }

  getBankBadgeClass(bankName: string): string {
    const name = (bankName || '').toUpperCase();
    if (name === 'ICICI') return 'bank-icici';
    if (name === 'SBI') return 'bank-sbi';
    return 'bank-default';
  }

  onFileSelected(event: any) {
    const file = event.target?.files?.[0] || null;
    this.selectedFile = file;
  }

  onUpload() {
    if (!this.selectedFile) return;
    this.loading = true;

    const formData = new FormData();
    formData.append('file', this.selectedFile);
    formData.append('bankName', this.bankName);

    this.http.post<Transaction[]>('http://localhost:8080/api/statement/upload', formData)
      .subscribe({
        next: (res) => {
          console.log("Received Clean Java List:", res);

          // res is now the array directly! No need for res.transactions
          this.transactions = res.map(item => ({
            ...item,
            isEditing: false
          }));
          this.updateAnalytics();

          this.loading = false;
          this.showToast(`Extracted ${this.transactions.length} transactions from statement.`, 'success');
        },
        error: (err) => {
          console.error('Upload failed', err);
          this.loading = false;
          this.showToast('Failed to process PDF. Verify the backend is running.', 'error');
        }
      });
  }

  deleteItem(index: number) {
    const item = this.transactions[index];

    if (confirm("Are you sure you want to delete this transaction?")) {

      // Scenario 1: It has an ID (Already saved in Oracle)
      if (item.id) {
        this.http.delete(`http://localhost:8080/api/statement/${item.id}`, { responseType: 'text' })
          .subscribe({
            next: () => {
              this.removeAndRefresh(index);
            },
            error: (err) => {
              console.error("DB Delete failed", err);
              this.showToast("Could not delete transaction from database.", "error");
            }
          });
      }
      // Scenario 2: No ID (New or just uploaded, not yet saved)
      else {
        this.removeAndRefresh(index);
      }
    }
  }

  // Helper to clean UI
  removeAndRefresh(index: number) {
    this.transactions.splice(index, 1);
    this.updateAnalytics(); // Recalculate your charts
  }

  saveAll() {

    // Map through transactions to ensure date is consistent
    const cleanedData = this.transactions.map(t => {
      let finalDate = t.date;

      // If the date is in YYYY-MM-DD (from date picker), convert to DD-MM-YYYY
      if (finalDate.includes('-') && finalDate.split('-')[0].length === 4) {
        const [y, m, d] = finalDate.split('-');
        finalDate = `${d}-${m}-${y}`;
      }

      return { ...t, date: finalDate };
    });
    this.http.post<Transaction[]>('http://localhost:8080/api/statement/save-all', cleanedData)
      .subscribe({
        next: (res) => {
          // Update UI with the IDs returned from Oracle
          this.transactions = res.map(t => ({ ...t, isEditing: false }));
          this.updateAnalytics();
          this.showToast(`Saved ${res.length} transactions and synchronized IDs.`, 'success');
        },
        error: (err) => {
          console.error('Save failed', err);
          this.showToast('Failed to save transactions to database.', 'error');
        }
      });
  }

  addManualTransaction() {
    const today = new Date();
    const d = String(today.getDate()).padStart(2, '0');
    const m = String(today.getMonth() + 1).padStart(2, '0');
    const y = today.getFullYear();

    const newTx: Transaction = {
      date: this.toPickerFormat(`${d}-${m}-${y}`), // Match <input type="date"> format while editing
      type: 'Debit',
      amount: 0,
      category: 'Other',
      bankName: this.bankName || 'ICICI',
      isEditing: true
    };

    this.transactions.unshift(newTx);
  }
  fetchFromDb() {
    this.loading = true;

    // 1. Calculate the Start Date (1st of the month)
    // Note: Month in JS Date is 0-indexed, so we subtract 1
    const start = new Date(this.selectedYear, this.selectedMonth - 1, 1);
    const startDateStr = this.formatToISO(start);

    // 2. Calculate the End Date (Last day of the month)
    // Setting day to 0 of the next month gives the last day of current month
    const end = new Date(this.selectedYear, this.selectedMonth, 0);
    const endDateStr = this.formatToISO(end);

    console.log(`Fetching from ${startDateStr} to ${endDateStr}`);

    this.http.get<Transaction[]>(
      `http://localhost:8080/api/statement/fetch?startDate=${startDateStr}&endDate=${endDateStr}`
    ).subscribe({
      next: (res) => {
        this.transactions = res.map(t => ({ ...t, isEditing: false }));
        this.updateAnalytics();
        this.loading = false;
        this.showToast(
          res.length > 0
            ? `Loaded ${res.length} transactions for ${this.currentMonthLabel}.`
            : `No transactions found for ${this.currentMonthLabel}.`,
          res.length > 0 ? 'info' : 'info'
        );
      },
      error: (err) => {
        console.error(err);
        this.loading = false;
        this.showToast('Could not fetch records from database.', 'error');
      }
    });
  }

  // Helper to ensure date is always YYYY-MM-DD for the API
  formatToISO(date: Date): string {
    const y = date.getFullYear();
    const m = String(date.getMonth() + 1).padStart(2, '0');
    const d = String(date.getDate()).padStart(2, '0');
    return `${y}-${m}-${d}`;
  }

  updateAnalytics() {
    this.totalIncome = 0;
    this.totalExpense = 0;

    const incomeMap = new Map<string, number>();
    const expenseMap = new Map<string, number>();

    this.transactions.forEach(t => {
      const amt = Math.abs(Number(t.amount));
      if (t.type === 'Credit') {
        this.totalIncome += amt;
        incomeMap.set(t.category, (incomeMap.get(t.category) || 0) + amt);
      } else {
        this.totalExpense += amt;
        expenseMap.set(t.category, (expenseMap.get(t.category) || 0) + amt);
      }
    });

    // Prepare Income Chart Data
    this.incomePieData = {
      labels: Array.from(incomeMap.keys()),
      datasets: [{
        data: Array.from(incomeMap.values()),
        label: 'Income',
        backgroundColor: this.incomePalette,
        borderColor: '#ffffff',
        borderWidth: 2,
        borderRadius: 6,
        hoverOffset: 10
      }]
    };

    // Prepare Expense Chart Data
    this.expensePieData = {
      labels: Array.from(expenseMap.keys()),
      datasets: [{
        data: Array.from(expenseMap.values()),
        label: 'Expenses',
        backgroundColor: this.expensePalette,
        borderColor: '#ffffff',
        borderWidth: 2,
        borderRadius: 6,
        hoverOffset: 10
      }]
    };

    // Populate Category Summary Breakdown (sorted descending)
    this.categorySummary = Array.from(expenseMap.entries())
      .map(([name, total]) => ({
        name,
        total,
        percent: this.totalExpense > 0 ? (total / this.totalExpense) * 100 : 0
      }))
      .sort((a, b) => b.total - a.total);
  }

  deleteMonthData() {
    const start = new Date(this.selectedYear, this.selectedMonth - 1, 1);
    const end = new Date(this.selectedYear, this.selectedMonth, 0);
    const startDateStr = this.formatToISO(start);
    const endDateStr = this.formatToISO(end);

    if (confirm(`Are you sure you want to delete ALL records for ${this.selectedMonth}/${this.selectedYear}?`)) {
      this.http.delete(`http://localhost:8080/api/statement/delete-range?startDate=${startDateStr}&endDate=${endDateStr}`, { responseType: 'text' })
        .subscribe({
          next: () => {
            this.showToast(`Cleared records for ${this.currentMonthLabel}.`, 'success');
            this.transactions = []; // Clear UI
            this.updateAnalytics(); // Reset charts
          },
          error: (err) => this.showToast('Delete failed: ' + err.message, 'error')
        });
    }
  }

  sortBy(column: string) {
    if (this.sortColumn === column) {
      this.sortDirection = this.sortDirection === 'asc' ? 'desc' : 'asc';
    } else {
      this.sortColumn = column;
      this.sortDirection = 'asc';
    }

    this.transactions.sort((a: any, b: any) => {
      let aVal = a[column];
      let bVal = b[column];

      if (column === 'date') {
        // Split "DD-MM-YYYY" and compare as YYYYMMDD numbers
        const pA = aVal.split('-');
        const pB = bVal.split('-');
        aVal = parseInt(pA[2] + pA[1] + pA[0]);
        bVal = parseInt(pB[2] + pB[1] + pB[0]);
      }

      if (aVal < bVal) return this.sortDirection === 'asc' ? -1 : 1;
      if (aVal > bVal) return this.sortDirection === 'asc' ? 1 : -1;
      return 0;
    });
  }
  // Helper to show sort icons in UI
  getSortIcon(column: string): string {
    if (this.sortColumn !== column) return '⇅';
    return this.sortDirection === 'asc' ? '▲' : '▼';
  }

  toPickerFormat(dateStr: string): string {
    if (!dateStr || !dateStr.includes('-')) return '';
    const parts = dateStr.split('-');
    // If it's already yyyy-mm-dd, return it
    if (parts[0].length === 4) return dateStr;
    // Otherwise convert dd-mm-yyyy to yyyy-mm-dd
    return `${parts[2]}-${parts[1]}-${parts[0]}`;
  }

  // 2. Convert yyyy-MM-dd -> dd-MM-yyyy (for the Data/DB)
  toDataFormat(dateStr: string): string {
    console.log(dateStr);
    if (!dateStr || !dateStr.includes('-')) return dateStr;
    const parts = dateStr.split('-');
    console.log(parts);
    // If it's already dd-mm-yyyy, return it
    if (parts[2].length === 4) return dateStr;
    // Otherwise convert yyyy-mm-dd to dd-mm-yyyy
    return `${parts[2]}-${parts[1]}-${parts[0]}`;
  }

  toggleEdit(item: Transaction) {
    if (!item.isEditing) {
      // ENTERING EDIT MODE: Convert to picker format
      item.date = this.toPickerFormat(item.date);
    } else {
      // SAVING: Convert back to your preferred dd-MM-yyyy
      item.date = this.toDataFormat(item.date);
      this.updateAnalytics();
    }
    item.isEditing = !item.isEditing;
  }

  fetchTrendData() {
    this.loading = true;

    const startStr = this.formatToISO(new Date(this.trendYearStart, this.trendMonthStart - 1, 1));
    const endStr = this.formatToISO(new Date(this.trendYearEnd, this.trendMonthEnd, 0));

    const url = `http://localhost:8080/api/statement/category-trend?category=${this.trendCategory}&startDate=${startStr}&endDate=${endStr}`;

    this.http.get<Transaction[]>(url).subscribe({
      next: (res) => {
        this.hasTrendRun = true;
        this.processTrendData(res); // 👈 Calls the processor we just wrote
        this.loading = false;
      },
      error: (err) => {
        console.error(err);
        this.hasTrendRun = true;
        this.loading = false;
        this.showToast('No data found for this range/category.', 'error');
      }
    });
  }

  processTrendData(data: Transaction[]) {
    const inflowMap = new Map<string, number>();
    const outflowMap = new Map<string, number>();

    this.trendTotalInflow = 0;
    this.trendTotalOutflow = 0;

    // 1. Generate Months (Initialize)
    let current = new Date(this.trendYearStart, this.trendMonthStart - 1, 1);
    const stopAt = new Date(this.trendYearEnd, this.trendMonthEnd - 1, 1);
    while (current <= stopAt) {
      const label = current.toLocaleString('default', { month: 'short', year: 'numeric' });
      inflowMap.set(label, 0);
      outflowMap.set(label, 0);
      current.setMonth(current.getMonth() + 1);
    }

    // 2. Fill Data
    data.forEach(t => {
      const parts = t.date.split('-');
      const d = new Date(parseInt(parts[2]), parseInt(parts[1]) - 1, parseInt(parts[0]));
      const label = d.toLocaleString('default', { month: 'short', year: 'numeric' });

      const amount = Math.abs(t.amount);
      if (t.type === 'Credit') {
        inflowMap.set(label, (inflowMap.get(label) || 0) + amount);
        this.trendTotalInflow += amount;
      } else {
        outflowMap.set(label, (outflowMap.get(label) || 0) + amount);
        this.trendTotalOutflow += amount;
      }
    });

    // 3. CALCULATE AVERAGES
    const totalMonths = inflowMap.size;
    this.avgInflow = totalMonths > 0 ? this.trendTotalInflow / totalMonths : 0;
    this.avgOutflow = totalMonths > 0 ? this.trendTotalOutflow / totalMonths : 0;

    // 4. Update the Bar Chart (Same as previous step)
    const sortedLabels = Array.from(inflowMap.keys()).sort((a, b) => {
      return new Date(a).getTime() - new Date(b).getTime();
    });

    this.trendChartData = {
      labels: sortedLabels,
      datasets: [
        {
          data: sortedLabels.map(l => inflowMap.get(l) || 0),
          label: 'Inflow',
          backgroundColor: '#10b981',
          hoverBackgroundColor: '#059669',
          borderRadius: 6,
          maxBarThickness: 42
        },
        {
          data: sortedLabels.map(l => outflowMap.get(l) || 0),
          label: 'Outflow',
          backgroundColor: '#f43f5e',
          hoverBackgroundColor: '#e11d48',
          borderRadius: 6,
          maxBarThickness: 42
        }
      ]
    };
  }

    askAi() {
    this.isAiThinking = true;
    this.aiInsightResponse = "";

    const url = `http://localhost:8080/api/statement/ai-chat?startDate=${this.aiTabStart}&endDate=${this.aiTabEnd}`;
    
    // Sending the question as plain text
    this.http.post<any>(url, this.userQuestion).subscribe({
      next: (res) => {
        this.aiInsightResponse = res.response;
        this.isAiThinking = false;
      },
      error: () => {
        this.aiInsightResponse = "AI failed to respond. Check if your local LLM server (e.g., LM Studio) is running.";
        this.isAiThinking = false;
      }
    });
  }

  downloadUnlocked() {
    if (!this.selectedFile || !this.pdfPassword) {
      this.showToast('Please select a PDF file and enter its password.', 'error');
      return;
    }

    const formData = new FormData();
    formData.append('file', this.selectedFile);
    formData.append('password', this.pdfPassword);

    // IMPORTANT: 'responseType: blob' is required for downloading files
    this.http.post('http://localhost:8080/api/statement/unlock', formData, {
      responseType: 'blob'
    }).subscribe({
      next: (blob: Blob) => {
        // Create a temporary link and trigger a click to download
        const url = window.URL.createObjectURL(blob);
        const link = document.createElement('a');
        link.href = url;
        link.download = `unlocked_${this.selectedFile?.name}`;
        link.click();

        // Clean up memory
        window.URL.revokeObjectURL(url);
        this.pdfPassword = ''; // Clear password for security
        this.showToast('Unlocked PDF downloaded successfully.', 'success');
      },
      error: (err) => {
        if (err.status === 401) this.showToast('Incorrect PDF password.', 'error');
        else this.showToast('Failed to unlock PDF.', 'error');
      }
    });
  }
}