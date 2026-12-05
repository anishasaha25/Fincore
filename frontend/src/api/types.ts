export type Role = 'CUSTOMER' | 'ADMIN' | 'AUDITOR';
export type Me = { id: number; email: string; fullName: string; role: Role; status: string };

export type Account = { id: number; number: string; kind: string; currency: string; balance: number; status: string; createdAt: string };
export type Entry = {
  id: number; transactionId: string; ref: string; kind: string; status: string; direction: 'DEBIT' | 'CREDIT';
  amount: number; balanceAfter: number; counterparty: string; reference: string | null; createdAt: string;
  category?: string; categorySource?: CategorySource;
};
export type EntryPage = { items: Entry[]; nextBefore: number | null };
export type Limits = { dailyLimit: number; perTxnLimit: number };
export type Beneficiary = { id: number; accountId: number; accountNumberMasked: string; nickname: string; createdAt: string };

export type PaymentStatus = 'INITIATED' | 'VALIDATED' | 'PROCESSING' | 'SUCCESS' | 'FAILED' | 'REVERSED';
export type StatusChange = { fromStatus: string | null; toStatus: PaymentStatus; note: string | null; at: string };
export type Transfer = {
  id: string; ref: string; kind: string; status: PaymentStatus; failureCode?: string; fromAccountId: number; toAccountId: number;
  amount: number; currency: string; reference?: string; reverses?: string; createdAt: string; history?: StatusChange[];
  category?: string; categorySource?: CategorySource;
};

export type Instrument = { symbol: string; name: string; sector: string; lastPrice: number; prevClose: number; changePct: number; closes: number[] };
export type Holding = {
  symbol: string; name: string; sector: string; quantity: number; avgCost: number; lastPrice: number; marketValue: number;
  costBasis: number; unrealized: number; unrealizedPct: number; realized: number; dayChange: number; weightPct: number;
};
export type Slice = { label: string; value: number; pct: number };
export type Portfolio = {
  marketValue: number; costBasis: number; unrealized: number; unrealizedPct: number; realized: number; dayChange: number;
  holdings: Holding[]; bySector: Slice[];
};
export type PerfPoint = { date: string; value: number; invested: number };
export type Order = {
  id: string; symbol: string; side: 'BUY' | 'SELL'; quantity: number; fillPrice: number; amount?: number; status: 'FILLED' | 'REJECTED';
  rejectCode?: string; realizedPnl?: number; transactionId?: string; accountId: number; createdAt: string;
};

export type Refund = {
  id: number; transactionId: string; ref: string; amount: number; toAccount: string; reason: string; status: 'PENDING' | 'APPROVED' | 'REJECTED';
  requestedBy: string; decisionNote?: string; reversalId?: string; createdAt: string; decidedAt?: string;
};

export type DayVolume = { day: string; count: number; volume: number; failed: number };
export type Overview = {
  customers: number; transactionsToday: number; volumeToday: number; failedToday: number; successRate: number; openFlags: number;
  pendingRefunds: number; outboxPending: number; outboxDead: number; last14Days: DayVolume[];
};
export type CustomerRow = {
  id: number; fullName: string; email: string; role: Role; status: string; accounts: number; totalBalance: number; openFlags: number;
  lockedUntil?: string; createdAt: string;
};
export type CustomerDetail = { customer: CustomerRow; accounts: { id: number; number: string; kind: string; balance: number; status: string }[] };
export type TxnRow = {
  id: string; ref: string; kind: string; status: PaymentStatus; failureCode?: string; amount: number; fromAccount: string; toAccount: string;
  customerName: string; flags: number; createdAt: string;
};
export type Flag = {
  id: number; ruleCode: string; ruleDescription: string; severity: 'LOW' | 'MEDIUM' | 'HIGH'; detail: string; status: 'OPEN' | 'IN_REVIEW' | 'CLEARED' | 'CONFIRMED';
  createdAt: string; decisionNote?: string; reviewedBy?: string; reviewedAt?: string; transactionId: string; ref: string; amount: number;
  txnStatus: PaymentStatus; fromAccount: string; toAccount: string; customerName: string; customerId: number;
};
export type Rule = { code: string; description: string; enabled: boolean; params: string; severity: 'LOW' | 'MEDIUM' | 'HIGH'; updatedAt: string };
export type ReconRun = {
  id: number; accountId: number; accountNumber: string; fileName: string; rowCount: number; matchedExact: number; matchedFuzzy: number;
  unmatched: number; duplicates: number; missingFromStatement: number; durationMs: number; periodFrom: string; periodTo: string;
  startedBy: string; createdAt: string;
};
export type ReconLine = { lineNo: number; valueDate: string; amount: number; reference?: string; outcome: 'EXACT' | 'FUZZY' | 'UNMATCHED' | 'DUPLICATE'; transactionId?: string; ref?: string; note?: string };
export type Missing = { transactionId: string; ref: string; date: string; amount: number; kind: string };
export type AuditRow = {
  id: number; actorId?: number; actorRole?: string; action: string; entityType: string; entityId: string; beforeState?: string; afterState?: string;
  correlationId?: string; createdAt: string;
};
export type AuditPage = { items: AuditRow[]; nextBefore: number | null };

// ---------------------------------------------------------------- AI features
export type CategorySource = 'RULE' | 'AI' | 'USER';
export type CategoryTotal = { category: string; amount: number; previous: number; count: number; ai: boolean };
export type Spending = { days: number; spent: number; previousSpent: number; received: number; categories: CategoryTotal[]; uncategorised: number; aiEnabled: boolean };
export type AiStatus = { enabled: boolean; provider: string; chatModel: string; fastModel: string };
export type AssistantStatus = { enabled: boolean; provider: string; model: string; remainingToday: number; dailyLimit: number };
export type TransferDraft = { fromAccountId: number; fromLabel: string; toAccountId: number; toLabel: string; amount: number; reference?: string };
export type AssistantReply = { answer: string; draft?: TransferDraft; suggestions: string[]; remainingToday: number; model: string };
export type FraudReview = {
  flagId: number; summary: string; recommendation: 'CLEAR' | 'CONFIRM' | 'REVIEW'; confidence: 'LOW' | 'MEDIUM' | 'HIGH';
  reasons: string[]; model: string; requestedBy: string; createdAt: string;
};
