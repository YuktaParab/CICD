// Pure helpers that turn a backend self-healing result into dashboard text.

export const STATUS_DETAILS = {
  SUCCESS: 'The patched code passed verification. It remains isolated until you explicitly approve GitHub publication.',
  UNVERIFIED: 'The failure could not be reproduced or verified, so no repair was applied.',
  NON_REPAIRABLE: 'This failure has no safe automatic repair strategy. Nothing was changed.',
  MANUAL_REVIEW: 'The diagnosis did not meet the automatic-repair confidence threshold. Review it manually.',
  REPAIR_FAILED: 'No verified repair was produced.',
  RETRY_EXHAUSTED: 'Every proposed patch failed verification. Nothing was written to the checkout.',
}

export const describePolicy = (policyDecision) => {
  if (!policyDecision) return null
  const label = policyDecision.status === 'ALLOWED' ? 'allowed'
    : policyDecision.status === 'MANUAL_REVIEW' ? 'manual review required' : 'rejected'
  return `${label}${policyDecision.reason ? ` — ${policyDecision.reason}` : ''}`
}

export const attemptPatchStatus = (attempt) => {
  switch (attempt.status) {
    case 'SUCCESS': return 'verified in Docker; isolated pending explicit publication approval'
    case 'VERIFICATION_FAILED':
    case 'RETRY_EXHAUSTED': return 'applied to an isolated copy, failed verification, discarded'
    case 'INVALID_PROPOSAL': return 'model response was not a usable patch'
    case 'REPAIR_FAILED': return attempt.patchProposal ? 'rejected, not applied' : 'no patch produced'
    default: return 'not attempted'
  }
}

export const describeVerification = (verification) => {
  if (!verification) return null
  if (verification.success) {
    const checks = verification.testsPassed ? 'build and tests passed' : 'compilation passed (no tests were run)'
    return `passed — exit ${verification.exitCode}, ${checks}`
  }
  const stage = verification.failureStage || 'unknown'
  const checks = stage === 'BUILD' ? 'build/compilation failed; tests not run'
    : stage === 'TEST' ? 'build passed; tests failed'
      : verification.buildPassed ? 'build passed; tests not run' : 'build and tests not run'
  return `failed — exit ${verification.exitCode}, stage ${stage} (${checks})`
    + (verification.failureReason ? `: ${verification.failureReason}` : '')
}

export const errorExcerpt = (verification) => {
  if (!verification || verification.success) return ''
  return `${verification.stderr || ''}\n${verification.stdout || ''}`.split(/\r?\n/)
    .filter((line) => /error|fail|exception/i.test(line))
    .slice(0, 8)
    .join('\n')
}

// Only a SUCCESS result exposes a patch as verified; any other status must not present one.
export const verifiedPatch = (result) => {
  if (!result || result.status !== 'SUCCESS') return null
  return (result.attempts || []).find((attempt) => attempt.status === 'SUCCESS')?.patchProposal || null
}
