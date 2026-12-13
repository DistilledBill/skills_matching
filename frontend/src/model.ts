import { useQuery } from '@tanstack/react-query'
import { fetchModel, type ModelInfo } from './api'

/** What the UI calls the model before the server has said which one it is. */
const FALLBACK_NAME = 'the model'

/** The name shown in the UI: Jev for TypeSafe, the model id (such as gpt-6-luna) for OpenAI. */
export function modelDisplayName(info: Partial<ModelInfo> | undefined): string {
  if (info?.provider === 'typesafe') return 'Jev'
  if (info?.provider === 'openai' && info.model) return info.model
  return FALLBACK_NAME
}

/** The active model, fetched once per page load (it can't change without restarting the server). */
export function useModelInfo() {
  return useQuery({ queryKey: ['model'], queryFn: fetchModel, staleTime: Infinity })
}

/** The active model's display name, or "the model" while it loads or if the lookup fails. */
export function useModelName(): string {
  return modelDisplayName(useModelInfo().data)
}
