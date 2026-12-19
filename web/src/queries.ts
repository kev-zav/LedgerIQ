import { useQuery, useQueryClient } from '@tanstack/react-query'
import { get } from './api'
import type { Account, Budget, Dashboard, Institution, LoanSummary, Paycheck, Recurring, Rule } from './types'

export const useDashboard = () => useQuery({ queryKey: ['dashboard'], queryFn: () => get<Dashboard>('/api/dashboard') })
export const useBudget = () => useQuery({ queryKey: ['budget'], queryFn: () => get<Budget>('/api/budget') })
export const useAccounts = () => useQuery({ queryKey: ['accounts'], queryFn: () => get<Account[]>('/api/accounts') })
export const useInstitutions = () => useQuery({ queryKey: ['institutions'], queryFn: () => get<Institution[]>('/api/institutions') })
export const useLoans = () => useQuery({ queryKey: ['loans'], queryFn: () => get<LoanSummary>('/api/loans') })
export const usePaychecks = () => useQuery({ queryKey: ['paychecks'], queryFn: () => get<Paycheck[]>('/api/paychecks') })
export const useRecurring = () => useQuery({ queryKey: ['recurring'], queryFn: () => get<Recurring[]>('/api/recurring') })
export const useRules = () => useQuery({ queryKey: ['rules'], queryFn: () => get<Rule[]>('/api/rules') })
export const useSettings = () => useQuery({ queryKey: ['settings'], queryFn: () => get<Record<string, string>>('/api/settings') })

/** Most changes ripple across screens (an allocation moves envelope, budget and dashboard numbers), so refresh broadly. */
export function useRefresh() {
  const qc = useQueryClient()
  return () => qc.invalidateQueries()
}
