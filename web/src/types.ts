// Shapes returned by the API. Fields that can be null on the server are optional here (nulls are omitted).

export type AccountType = 'DEPOSITORY' | 'CREDIT' | 'LOAN' | 'INVESTMENT' | 'OTHER'

export interface CardDetail {
  apr?: number
  promoApr?: number
  promoEndDate?: string
  statementBalance?: number
  statementDate?: string
  dueDate?: string
  minimumPayment?: number
  autopayEnabled?: boolean
}

export interface Account {
  id: number
  institutionId?: number
  institutionName?: string
  institutionStatus?: string
  name: string
  displayName?: string
  mask?: string
  type: AccountType
  subtype?: string
  source: 'PLAID' | 'FILE_IMPORT' | 'MANUAL'
  currentBalance?: number
  availableBalance?: number
  creditLimit?: number
  balanceAsOf?: string
  freshness: 'LIVE' | 'ESTIMATED' | 'CONFIRMED'
  openingBalance?: number
  openingDate?: string
  mirrorPattern?: string
  hidden: boolean
  lastActivityDate?: string
  card?: CardDetail
}

export interface Institution {
  id: number
  name: string
  source: string
  status: 'OK' | 'LOGIN_REQUIRED' | 'ERROR'
  statusDetail?: string
  lastSyncedAt?: string
  accountCount: number
}

export type EnvelopeType = 'BILL' | 'SPENDING' | 'OUTBOUND' | 'CARD_PAYMENT' | 'LOAN_PAYMENT'
export type TargetType = 'NONE' | 'MONTHLY' | 'PER_PAYCHECK' | 'BY_DATE'

export interface Envelope {
  id: number
  mainEnvelopeId: number
  name: string
  type: EnvelopeType
  destinationAccountId?: number
  linkedCardAccountId?: number
  targetType: TargetType
  targetAmount?: number
  targetDate?: string
  sortOrder: number
  balance: number
  assignedThisMonth: number
  spentThisMonth: number
  needed: number
}

export interface MainEnvelope {
  id: number
  accountId: number
  accountName: string
  name: string
  sortOrder: number
  accountBalance: number
  envelopesTotal: number
  readyToAssign: number
  envelopes: Envelope[]
}

export interface Budget {
  mains: MainEnvelope[]
  uncategorizedCount: number
}

export interface Allocation {
  envelopeId: number
  envelopeName: string
  amount: number
}

export interface Txn {
  id: number
  accountId: number
  accountName: string
  accountType: AccountType
  date: string
  amount: number
  merchant?: string
  description: string
  category?: string
  pending: boolean
  source: string
  transfer: boolean
  notes?: string
  allocations: Allocation[]
}

export interface Paycheck {
  id: number
  depositDate: string
  officialPayDate?: string
  netTotal: number
  deposits: { txnId: number; accountId: number; accountName: string; amount: number }[]
}

export interface Loan {
  id: number
  servicer: string
  groupCode: string
  loanType: string
  regulatoryRate: number
  effectiveRate: number
  principal: number
  unpaidInterest: number
  balance: number
  dailyInterest: number
  monthlyPayment: number
  dueDay: number
  accruedThrough: string
}

export interface LoanSummary {
  loans: Loan[]
  totalBalance: number
  totalPrincipal: number
  totalUnpaidInterest: number
  dailyInterest: number
  monthlyPayment: number
  nextDueDate?: string
}

export interface Projection {
  months: number
  totalInterest: number
  payoffDate: string
  balanceByMonth: number[]
}

export interface ForecastEvent {
  date: string
  amount: number
  label: string
}

export interface Forecast {
  accountId?: number
  accountName?: string
  floor: number
  points: { date: string; balance: number }[]
  low?: { date: string; balance: number }
  events: ForecastEvent[]
  belowFloor: boolean
}

export interface Alert {
  id: number
  type: string
  severity: 'INFO' | 'WARN' | 'CRITICAL'
  message: string
  createdAt: string
  read: boolean
}

export interface Dashboard {
  netWorth: number
  netWorthChange30d?: number
  assets: number
  liabilities: number
  netWorthSeries: { date: string; value: number }[]
  mains: MainEnvelope[]
  uncategorizedCount: number
  forecast: Forecast
  upcoming: ForecastEvent[]
  credit: { totalLimit: number; totalUsed: number; utilization?: number; cards: number }
  loans: LoanSummary
  alerts: Alert[]
}

export interface Recurring {
  id: number
  accountId: number
  accountName: string
  name: string
  amount: number
  frequency: string
  lastSeen: string
  nextExpected: string
  income: boolean
  status: 'ACTIVE' | 'MISSED' | 'IGNORED'
}

export interface Rule {
  id: number
  priority: number
  pattern: string
  accountId?: number
  amountMin?: number
  amountMax?: number
  envelopeId?: number
  markAsTransfer: boolean
}
