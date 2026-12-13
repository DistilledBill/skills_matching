import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { Link } from 'react-router-dom'
import { api, type JobSpec } from '../api'
import { ErrorBox } from '../components/ErrorBox'
import { segmentColor, WeightStack } from '../components/WeightStack'
import { fixed, humanize } from '../format'
import { useModelName } from '../model'
import { useResults } from '../results'

export function JobsPage() {
  const queryClient = useQueryClient()
  const model = useModelName()
  const jobs = useQuery({ queryKey: ['jobs'], queryFn: api.jobs })
  // Picks up specs edited in the IDE without restarting the app.
  const reload = useMutation({
    mutationFn: api.reloadJobs,
    onSuccess: () => void queryClient.invalidateQueries({ queryKey: ['jobs'] }),
  })
  const invalid = reload.data ? Object.entries(reload.data.errors) : []
  return (
    <>
      <div className="title-row">
        <h1>Jobs</h1>
        <div className="actions">
          <button className="button button-secondary" onClick={() => reload.mutate()} disabled={reload.isPending}>
            {reload.isPending ? 'Reloading…' : 'Reload specs from disk'}
          </button>
          <Link className="button" to="/jobs/new">
            New job
          </Link>
        </div>
      </div>
      <p className="lede">Each job spec defines what {model} assesses. Pick one to screen resumes against it.</p>
      {reload.data && (
        <div className={invalid.length ? 'error-box' : 'notice'} role="status">
          <p>
            Reloaded {reload.data.loaded.length} spec{reload.data.loaded.length === 1 ? '' : 's'} from disk
            {reload.data.removed.length ? `; removed ${reload.data.removed.join(', ')} (file gone)` : ''}.
          </p>
          {invalid.map(([id, errs]) => (
            <p key={id}>
              <code>{id}</code> is invalid and was not reloaded: {errs.join('; ')}
            </p>
          ))}
        </div>
      )}
      <ErrorBox error={reload.error} />
      {jobs.isPending && <p className="muted">Loading job specs…</p>}
      <ErrorBox error={jobs.error} />
      <div className="card-grid">
        {jobs.data?.map((job) => (
          <JobCard key={job.id} job={job} />
        ))}
      </div>
    </>
  )
}

function JobCard({ job }: { job: JobSpec }) {
  const results = useResults()
  const run = results.get(job.id)
  const t = job.thresholds
  return (
    <article className="card job-card">
      <header>
        <h2>{job.title}</h2>
        <code className="muted">{job.id}</code>
        <span className="target-level">Target level: {job.targetLevel}</span>
      </header>
      <p className="summary">{job.summary}</p>

      <h3>Must-haves</h3>
      <ul className="plain">
        {job.mustHaves.map((m) => (
          <li key={m.id}>
            <span className="item-title">{humanize(m.id)}</span>
            {m.requirement}
          </li>
        ))}
      </ul>

      <h3>Skills</h3>
      <div className="weights-block">
        <ul className="weights">
          {job.skills.map((c, i) => (
            <li key={c.id}>
              <span className="swatch" style={{ background: segmentColor(i) }} aria-hidden="true" />
              <span>{humanize(c.id)}</span>
              <span className="num">{fixed(c.weight)}</span>
            </li>
          ))}
        </ul>
        <WeightStack skills={job.skills} />
      </div>

      <p className="muted small">
        Thresholds: pass ≥ {fixed(t.mustHavePass)} · fail &lt; {fixed(t.mustHaveFail)} · min confidence{' '}
        {fixed(t.minConfidence)}
      </p>

      <footer className="actions">
        <Link className="button" to={`/jobs/${job.id}/screen`}>
          Screen resumes
        </Link>
        <Link className="button button-secondary" to={`/jobs/${job.id}/edit`}>
          Edit
        </Link>
        {run && (
          <Link className="button button-secondary" to={`/jobs/${job.id}/results`}>
            Latest results
          </Link>
        )}
      </footer>
    </article>
  )
}
