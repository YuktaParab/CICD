import { useEffect, useMemo, useState } from 'react'

const request = async (url, options = {}) => {
  const response = await fetch(url, { credentials: 'include', ...options })
  const data = await response.json().catch(() => ({}))
  if (!response.ok) {
    const requestError = new Error(data.error || 'Request failed')
    requestError.status = response.status
    requestError.data = data
    throw requestError
  }
  return data
}

function App() {
  const [connected, setConnected] = useState(false)
  const [repositories, setRepositories] = useState([])
  const [selectedRepository, setSelectedRepository] = useState(null)
  const [branches, setBranches] = useState([])
  const [selectedBranch, setSelectedBranch] = useState('')
  const [search, setSearch] = useState('')
  const [repositoriesLoading, setRepositoriesLoading] = useState(true)
  const [branchesLoading, setBranchesLoading] = useState(false)
  const [checkoutLoading, setCheckoutLoading] = useState(false)
  const [repairLoading, setRepairLoading] = useState(false)
  const [workingDirectory, setWorkingDirectory] = useState('')
  const [repairResult, setRepairResult] = useState(null)
  const [buildLog, setBuildLog] = useState('npm test\n')
  const [page, setPage] = useState(window.location.pathname === '/pipeline-repair' ? 'pipeline-repair' : 'workspace')
  const [error, setError] = useState(new URLSearchParams(window.location.search).get('githubError') || '')

  const filteredRepositories = useMemo(() => repositories.filter((repository) => {
    const fullName = `${repository.owner?.login}/${repository.name}`.toLowerCase()
    return fullName.includes(search.toLowerCase())
  }), [repositories, search])

  const loadRepositories = async () => {
    setRepositoriesLoading(true)
    try {
      setRepositories(await request('/api/github/repos'))
      setError('')
    } catch (requestError) {
      setError(requestError.message)
    } finally {
      setRepositoriesLoading(false)
    }
  }

  useEffect(() => {
    request('/api/github/status')
      .then((status) => {
        setConnected(status.connected)
        if (status.connected) return loadRepositories()
        setRepositoriesLoading(false)
      })
      .catch((requestError) => setError(requestError.message))
  }, [])

  useEffect(() => {
    const handlePopState = () => setPage(window.location.pathname === '/pipeline-repair' ? 'pipeline-repair' : 'workspace')
    window.addEventListener('popstate', handlePopState)
    return () => window.removeEventListener('popstate', handlePopState)
  }, [])

  const connectGithub = () => {
    window.location.href = '/api/github/login'
  }

  const selectRepository = async (repository) => {
    setSelectedRepository(repository)
    setSelectedBranch('')
    setBranches([])
    setWorkingDirectory('')
    setRepairResult(null)
    setError('')
    setBranchesLoading(true)
    try {
      setBranches(await request(`/api/github/repos/${encodeURIComponent(repository.owner.login)}/${encodeURIComponent(repository.name)}/branches`))
    } catch (requestError) {
      setError(requestError.message)
    } finally {
      setBranchesLoading(false)
    }
  }

  const continueToPipeline = () => {
    setError('')
    setRepairResult(null)
    window.history.pushState({}, '', '/pipeline-repair')
    setPage('pipeline-repair')
  }

  const repositoryIdentifier = selectedRepository
    ? `${selectedRepository.owner.login}/${selectedRepository.name}`
    : ''

  const checkoutRepository = async () => {
    if (!selectedRepository || !selectedBranch) return
    setCheckoutLoading(true)
    setError('')
    setWorkingDirectory('')
    setRepairResult(null)
    try {
      const owner = encodeURIComponent(selectedRepository.owner.login)
      const repo = encodeURIComponent(selectedRepository.name)
      const result = await request(`/api/github/repos/${owner}/${repo}/checkout`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ branch: selectedBranch }),
      })
      setWorkingDirectory(result.workingDirectory)
    } catch (requestError) {
      setError(requestError.message)
    } finally {
      setCheckoutLoading(false)
    }
  }

  const runRepair = async () => {
    if (!workingDirectory || !buildLog.trim()) return
    setRepairLoading(true)
    setError('')
    setRepairResult(null)
    try {
      const result = await request('/api/self-healing/run', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({
          buildLog,
          repository: repositoryIdentifier,
          workingDirectory,
        }),
      })
      setRepairResult(result)
    } catch (requestError) {
      if (requestError.data?.status && requestError.data.attempts) {
        setRepairResult(requestError.data)
        setError('')
      } else {
        setError(requestError.message)
      }
    } finally {
      setRepairLoading(false)
    }
  }

  const returnToWorkspace = () => {
    window.history.pushState({}, '', '/')
    setPage('workspace')
  }

  if (page === 'pipeline-repair') {
    return (
      <main className="app-shell">
        <nav className="topbar">
          <div className="brand"><span className="brand-mark">✦</span><span>Self-Healing CI/CD Platform</span></div>
          <div className="connection-pill connected"><span className="status-dot" /> GitHub Connected ✓</div>
        </nav>
        <section className="workflow pipeline-page">
          <div className="eyebrow">MILESTONE 2 <span>•</span> PIPELINE / REPAIR</div>
          <h1>Pipeline repair is <span>ready.</span></h1>
          <p className="hero-copy">Check out the selected branch, provide the failing build log, and start a bounded repair run.</p>
          {error && <div className="notice error">{error}</div>}
          {selectedRepository && selectedBranch ? (
            <div className="selection-summary pipeline-selection">
              <div><small>Selected Repository</small><strong>{selectedRepository.owner.login}/{selectedRepository.name}</strong></div>
              <div><small>Selected Branch</small><strong>{selectedBranch}</strong></div>
            </div>
          ) : (
            <div className="notice">Select a repository and branch before opening the pipeline workspace.</div>
          )}
          {selectedRepository && selectedBranch && (
            <>
              <div className="hero-actions">
                <button type="button" className="primary-button" onClick={checkoutRepository}
                  disabled={checkoutLoading || Boolean(workingDirectory)}>
                  {checkoutLoading ? 'Checking out...' : workingDirectory ? 'Repository checked out ✓' : 'Checkout repository →'}
                </button>
              </div>
              {workingDirectory && (
                <div className="connect-panel">
                  <h2>Run self-healing repair</h2>
                  <p>Paste the failing build output. The backend will parse it, propose a patch, verify it, and stop at its retry limit.</p>
                  <textarea className="search-input" rows="8" value={buildLog} onChange={(event) => setBuildLog(event.target.value)} aria-label="Build log" />
                  <div className="hero-actions">
                    <button type="button" className="primary-button" onClick={runRepair} disabled={repairLoading || !buildLog.trim()}>
                      {repairLoading ? 'Running repair...' : 'Start self-healing →'}
                    </button>
                  </div>
                </div>
              )}
              {repairResult && (
                <div className={`notice ${repairResult.status === 'SUCCESS' ? 'success' : 'error'}`}>
                  <strong>Status: {repairResult.status}</strong>
                  {repairResult.rootCause && <p>Root cause: {repairResult.rootCause.rootCause} ({Math.round((repairResult.rootCause.confidence || 0) * 100)}% confidence)</p>}
                  {repairResult.repairPlan && <p>Strategy: {repairResult.repairPlan.repairStrategy}</p>}
                  {repairResult.attempts?.length > 0 && (() => {
                    const latestAttempt = repairResult.attempts[repairResult.attempts.length - 1]
                    const patchStatus = latestAttempt.patchProposal?.success ? 'generated and applied' : 'not applied'
                    return <p>Patch: {patchStatus}{latestAttempt.failureReason ? ` — ${latestAttempt.failureReason}` : ''}</p>
                  })()}
                  {repairResult.verification && (
                    <p>
                      Docker verification: {repairResult.verification.success ? 'passed' : 'failed'}
                      {` (exit ${repairResult.verification.exitCode}, stage ${repairResult.verification.failureStage || 'complete'})`}
                      {repairResult.verification.failureReason ? ` — ${repairResult.verification.failureReason}` : ''}
                    </p>
                  )}
                  <p>Attempts: {repairResult.attempts?.length || 0}</p>
                  {repairResult.attempts?.map((attempt) => (
                    <div key={attempt.attemptNumber}>
                      Attempt {attempt.attemptNumber}: {attempt.status}{attempt.failureReason ? ` — ${attempt.failureReason}` : ''}
                    </div>
                  ))}
                </div>
              )}
            </>
          )}
          <div className="hero-actions">
            <button type="button" className="secondary-button" onClick={returnToWorkspace}>← Change selection</button>
          </div>
        </section>
      </main>
    )
  }

  return (
    <main className="app-shell">
      <nav className="topbar">
        <div className="brand"><span className="brand-mark">✦</span><span>Self-Healing CI/CD Platform</span></div>
        <div className={`connection-pill ${connected ? 'connected' : 'offline'}`}>
          <span className="status-dot" /> {connected ? 'GitHub Connected ✓' : 'GitHub Not Connected'}
        </div>
      </nav>
      <section className="workflow">
        <div className="eyebrow">MILESTONE 2 <span>•</span> REPOSITORY WORKSPACE</div>
        <h1>Connect your <span>GitHub workspace.</span></h1>
        <p className="hero-copy">Choose a repository and branch to prepare the project for a future pipeline run.</p>
        {error && <div className="notice error">{error}</div>}
        {!connected ? (
          <div className="connect-panel">
            <h2>Start with GitHub</h2>
            <p>Authenticate securely with GitHub. Your password and OAuth token never pass through the frontend.</p>
            <button type="button" className="primary-button" onClick={connectGithub}>Connect GitHub <span>→</span></button>
          </div>
        ) : (
          <>
            <div className="section-heading"><div><span className="step">01</span><h2>Repository</h2></div><span className="count">{repositories.length} available</span></div>
            <input className="search-input" value={search} onChange={(event) => setSearch(event.target.value)} placeholder="Search repositories..." />
            {repositoriesLoading ? <div className="empty-state">Loading repositories...</div> : filteredRepositories.length === 0 ? (
              <div className="empty-state">{repositories.length === 0 ? 'No repositories available.' : 'No repositories match your search.'}</div>
            ) : (
              <div className="repository-list">
                {filteredRepositories.map((repository) => (
                  <button type="button" className={`repository-card ${selectedRepository?.owner.login === repository.owner.login && selectedRepository?.name === repository.name ? 'selected' : ''}`} key={`${repository.owner.login}/${repository.name}`} onClick={() => selectRepository(repository)}>
                    <span className="repo-symbol">◈</span>
                    <span className="repo-details"><strong>{repository.name}</strong><small>{repository.owner.login} · {repository.defaultBranch || 'No default branch'}</small></span>
                    <span className={`visibility ${repository.privateRepository ? 'private' : ''}`}>{repository.privateRepository ? 'Private' : 'Public'}</span>
                  </button>
                ))}
              </div>
            )}
            {selectedRepository && <div className="branch-panel">
              <div className="section-heading"><div><span className="step">02</span><h2>Branch</h2></div></div>
              {branchesLoading ? <div className="empty-state">Loading branches...</div> : branches.length === 0 ? (
                <div className="empty-state">No branches available for this repository.</div>
              ) : (
                <select value={selectedBranch} onChange={(event) => {
                  setSelectedBranch(event.target.value)
                  setWorkingDirectory('')
                  setRepairResult(null)
                  setError('')
                }} aria-label="Select branch">
                  <option value="">Select branch</option>
                  {branches.map((branch) => <option key={branch.name} value={branch.name}>{branch.name}</option>)}
                </select>
              )}
            </div>}
            {selectedRepository && selectedBranch && <div className="selection-summary">
              <div><small>Selected Repository</small><strong>{selectedRepository.owner.login}/{selectedRepository.name}</strong></div>
              <div><small>Selected Branch</small><strong>{selectedBranch}</strong></div>
              <button type="button" className="primary-button" onClick={continueToPipeline}>Continue to Pipeline →</button>
            </div>}
          </>
        )}
      </section>
    </main>
  )
}

export default App
