import { afterEach, describe, expect, it, vi } from 'vitest'
import { baseName, fetchModel, toApiError } from './api'
import { modelDisplayName } from './model'

describe('toApiError', () => {
  it('uses the problem detail from the API', async () => {
    const response = new Response(JSON.stringify({ title: 'Bad Request', detail: "'..' is not a folder inside resumes" }), {
      status: 400,
    })
    const error = await toApiError(response)
    expect(error.status).toBe(400)
    expect(error.message).toBe("'..' is not a folder inside resumes")
  })

  it('falls back when the body is not JSON', async () => {
    const error = await toApiError(new Response('oops', { status: 500 }))
    expect(error.message).toBe('Request failed (HTTP 500)')
  })
})

describe('baseName', () => {
  it('drops the extension like the service does', () => {
    expect(baseName('candidate_a.txt')).toBe('candidate_a')
    expect(baseName('resume.v2.pdf')).toBe('resume.v2')
    expect(baseName('noext')).toBe('noext')
  })
})

describe('the active model', () => {
  afterEach(() => vi.unstubAllGlobals())

  it('is read from /api/screenings/model', async () => {
    const fetchMock = vi.fn(
      async () => new Response(JSON.stringify({ provider: 'openai', model: 'gpt-6-luna', enabled: true })),
    )
    vi.stubGlobal('fetch', fetchMock)
    expect(await fetchModel()).toEqual({ provider: 'openai', model: 'gpt-6-luna', enabled: true })
    expect(fetchMock).toHaveBeenCalledWith('/api/screenings/model', undefined)
  })

  it('is called Jev for TypeSafe and by its id for OpenAI', () => {
    expect(modelDisplayName({ provider: 'typesafe', model: 'jev-latest', enabled: true })).toBe('Jev')
    expect(modelDisplayName({ provider: 'openai', model: 'gpt-6-luna', enabled: false })).toBe('gpt-6-luna')
  })

  it('has a neutral name until the server has answered', () => {
    expect(modelDisplayName(undefined)).toBe('the model')
    expect(modelDisplayName({} as never)).toBe('the model')
  })
})
