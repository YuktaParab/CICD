import { useEffect, useMemo, useRef, useState } from 'react'
import { request, runSelfHealing } from './api.js'
import { STATUS_DETAILS, attemptPatchStatus, describePolicy, describeVerification, errorExcerpt, verifiedPatch } from './repairResult.js'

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
  const [checkoutCommitSha, setCheckoutCommitSha] = useState('')
  const [repairResult, setRepairResult] = useState(null)
  const [repairStartedAt, setRepairStartedAt] = useState(null)
  const [publicationLoading, setPublicationLoading] = useState(false)
  const [publicationResult, setPublicationResult] = useState(null)
  const [now, setNow] = useState(Date.now())
  const repairInFlight = useRef(false)
  const [buildLog, setBuildLog] = useState('')
  const [page, setPage] = useState(window.location.pathname === '/pipeline-repair' ? 'pipeline-repair' : 'workspace')
  const [error, setError] = useState(new URLSearchParams(window.location.search).get('githubError') || '')

  useEffect(() => {
    if (!repairStartedAt) return undefined
    const timer = setInterval(() => setNow(Date.now()), 1000)
    return () => clearInterval(timer)
  }, [repairStartedAt])

  const elapsed = repairStartedAt ? Math.max(0, Math.floor((now - repairStartedAt) / 1000)) : 0
  const elapsedLabel = `${Math.floor(elapsed / 60)}:${String(elapsed % 60).padStart(2, '0')}`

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
    setCheckoutCommitSha('')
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
    setCheckoutCommitSha('')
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
      setCheckoutCommitSha(result.commitSha)
    } catch (requestError) {
      setError(requestError.message)
    } finally {
      setCheckoutLoading(false)
    }
  }

  const runRepair = async () => {
    // A ref (not state) blocks a second click that lands before React re-renders the disabled button.
    if (!workingDirectory || repairInFlight.current) return
    repairInFlight.current = true
    setRepairLoading(true)
    setRepairStartedAt(Date.now())
    setError('')
    setRepairResult(null)
    setPublicationResult(null)
    try {
      const outcome = await runSelfHealing({
        buildLog,
        repository: repositoryIdentifier,
        branch: selectedBranch,
        commitSha: checkoutCommitSha,
        workingDirectory,
      })
      if (outcome.result) setRepairResult(outcome.result)
      else setError(outcome.error)
    } finally {
      repairInFlight.current = false
      setRepairLoading(false)
      setRepairStartedAt(null)
    }

  }

  const publishRepair = async () => {
    if (!repairResult?.publicationId || !selectedRepository || !selectedBranch) return
    setPublicationLoading(true)
    setError('')
    try {
      const owner = selectedRepository.owner.login
      const repo = selectedRepository.name
      const repairBranch = `self-healing/${Date.now()}`
      const result = await request('/api/github/publish', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({
          approved: true,
          publicationId: repairResult.publicationId,
          repository: repositoryIdentifier,
          owner,
          repo,
          baseBranch: selectedBranch,
          repairBranch,
          commitMessage: 'Apply verified self-healing repair',
          pullRequestTitle: 'Apply verified self-healing repair',
          pullRequestBody: 'This repair was generated and verified by the Self-Healing CI/CD Platform.',
        }),
      })
      setPublicationResult(result)
    } catch (requestError) {
      setError(requestError.message)
    } finally {
      setPublicationLoading(false)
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
          <div className={`connection-pill ${connected ? 'connected' : 'offline'}`}>
            <span className="status-dot" /> {connected ? 'GitHub Connected ✓' : 'GitHub Not Connected'}
          </div>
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
              {checkoutCommitSha && <div><small>Checked-out Commit</small><strong>{checkoutCommitSha}</strong></div>}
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
                  <p>Paste the failing build output, or leave it empty and the backend will build the checkout in Docker to capture the real failure. It then proposes a patch, verifies it, and stops at its retry limit.</p>
                  <textarea className="search-input" rows="8" value={buildLog} onChange={(event) => setBuildLog(event.target.value)}
                    aria-label="Build log" placeholder={'Leave empty to detect the failure automatically, or paste output such as:\ncode.java:18: error: array creation with both dimension expression and initialization is illegal'} />
                  <div className="hero-actions">
                    <button type="button" className="primary-button" onClick={runRepair} disabled={repairLoading}>
                      {repairLoading ? `Running repair... ${elapsedLabel}` : buildLog.trim() ? 'Start self-healing →' : 'Detect failure and self-heal →'}
                    </button>
                  </div>
                  {repairLoading && <div className="notice">Building in Docker and waiting for the model. A run is stopped after about 5 minutes with a clear result; keep this page open.</div>}
                </div>
              )}
              {repairResult && (() => {
                const succeeded = repairResult.status === 'SUCCESS'
                const attempts = repairResult.attempts || []
                const patch = verifiedPatch(repairResult)
                return (
                  <div className={`notice ${succeeded ? 'success' : 'error'}`}>
                    <strong>Status: {repairResult.status}</strong>
                    {STATUS_DETAILS[repairResult.status] && <p>{STATUS_DETAILS[repairResult.status]}</p>}
                    {repairResult.checkout && <p>Verified checkout: {repairResult.checkout.repository} · branch {repairResult.checkout.branch} · commit {repairResult.checkout.commitSha} · {repairResult.checkout.workingDirectory}</p>}
                    {repairResult.rootCause && <p>Root cause: {repairResult.rootCause.rootCause} ({Math.round((repairResult.rootCause.confidence || 0) * 100)}% confidence)</p>}
                    {repairResult.policyDecision && <p>Policy: {describePolicy(repairResult.policyDecision)}</p>}
                    {repairResult.repairPlan && <p>Strategy: {repairResult.repairPlan.repairStrategy}{repairResult.repairPlan.relevantFilePath ? ` · file ${repairResult.repairPlan.relevantFilePath}` : ''}</p>}
                    {repairResult.verification && <p>Docker verification: {describeVerification(repairResult.verification)}</p>}
                    {repairResult.verification?.verificationCommand && (
                      <p>Verification command (inside Docker): <code>{repairResult.verification.verificationCommand}</code></p>
                    )}
                    {repairResult.verification?.javaSources?.length > 0 && (
                      <p>Java files passed to javac: <code>{repairResult.verification.javaSources.join(', ')}</code></p>
                    )}
                    {repairResult.verification
                      && (repairResult.verification.stdout || repairResult.verification.stderr) && (
                        <details>
                          <summary>Full Docker verification output</summary>
                          <pre className="output">
                            {[repairResult.verification.stderr, repairResult.verification.stdout]
                              .filter(Boolean).join('\n')}
                          </pre>
                        </details>
                      )}
                    <p>Attempts: {attempts.length}</p>
                    {attempts.map((attempt) => (
                      <div className="attempt" key={attempt.attemptNumber}>
                        <div>
                          Attempt {attempt.attemptNumber}: <strong>{attempt.status}</strong> — patch {attemptPatchStatus(attempt)}
                          {attempt.patchProposal?.filePath ? ` (${attempt.patchProposal.filePath})` : ''}
                        </div>
                        {attempt.failureReason && <div>Reason: {attempt.failureReason}</div>}
                        {attempt.verification && <div>Verification: {describeVerification(attempt.verification)}</div>}
                        {errorExcerpt(attempt.verification) && <pre className="output">{errorExcerpt(attempt.verification)}</pre>}
                      </div>
                    ))}
                    {patch && (
                      <div className="attempt">
                        <div>Verified patch: <code>{patch.filePath}</code> — {patch.summary}</div>
                        {patch.explanation && <div>{patch.explanation}</div>}
                        <div>The verified patch is isolated from the checked-out repository until you approve publication.</div>
                        <details>
                          <summary>Patched file content</summary>
                          <pre className="output">{patch.replacementContent}</pre>
                        </details>
                      </div>
                    )}
                    {patch && repairResult.publicationId && !publicationResult && (
                      <div className="attempt">
                        <div>Verified locally. Publishing creates a branch and pull request only after your explicit approval.</div>
                        <button type="button" className="secondary-button" onClick={publishRepair} disabled={publicationLoading}>
                          {publicationLoading ? 'Publishing...' : 'Approve and create pull request'}
                        </button>
                      </div>
                    )}
                    {publicationResult && (
                      <div className="attempt">
                        Pull request created: <a href={publicationResult.pullRequestUrl} target="_blank" rel="noreferrer">
                          {publicationResult.pullRequestUrl}
                        </a>
                      </div>
                    )}
                  </div>
                )
              })()}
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
                  setCheckoutCommitSha('')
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
