import { NavLink, Outlet } from 'react-router-dom'
import { useModelInfo } from '../model'

export function Layout() {
  const model = useModelInfo().data
  return (
    <div className="app">
      <header className="app-header">
        <NavLink to="/" className="brand">
          Resume Screening
        </NavLink>
        <nav>
          <NavLink to="/" end>
            Jobs
          </NavLink>
        </nav>
        {model && (
          <span className="model-note muted small">
            Model: <strong>{model.provider === 'typesafe' ? `Jev (${model.model})` : model.model}</strong>
            {!model.enabled && ' · no API key'}
          </span>
        )}
      </header>
      <main className="app-main">
        <Outlet />
      </main>
    </div>
  )
}
