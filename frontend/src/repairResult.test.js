import { test } from 'node:test'
import assert from 'node:assert/strict'
import { STATUS_DETAILS, attemptPatchStatus, describePolicy, describeVerification, errorExcerpt, verifiedPatch } from './repairResult.js'

test('policy decisions are shown honestly', () => {
  assert.match(describePolicy({ status: 'MANUAL_REVIEW', reason: 'confidence is low' }), /manual review required/)
})

const proposal = { success: true, filePath: 'code.java', summary: 'fix', replacementContent: 'class A {}' }
const failedJavac = {
  success: false, exitCode: 1, failureStage: 'BUILD', failureReason: 'Java compilation (javac) failed.',
  stdout: '', stderr: 'code.java:18: error: array creation with both dimension expression and initialization is illegal\n1 error',
}

test('a generated patch that failed verification is never shown as applied', () => {
  for (const status of ['VERIFICATION_FAILED', 'RETRY_EXHAUSTED']) {
    const text = attemptPatchStatus({ status, patchProposal: proposal })
    assert.match(text, /failed verification, discarded/)
    assert.doesNotMatch(text, /written to the checkout/)
  }
})

test('a verified patch is described as isolated until explicit publication approval', () => {
  assert.match(attemptPatchStatus({ status: 'SUCCESS', patchProposal: proposal }), /isolated pending explicit publication approval/)
  assert.match(STATUS_DETAILS.SUCCESS, /remains isolated/)
  assert.doesNotMatch(STATUS_DETAILS.SUCCESS, /written to the checked-out repository/)
})

test('invalid model output and rejected patches are labelled honestly', () => {
  assert.equal(attemptPatchStatus({ status: 'INVALID_PROPOSAL', patchProposal: null }), 'model response was not a usable patch')
  assert.equal(attemptPatchStatus({ status: 'REPAIR_FAILED', patchProposal: proposal }), 'rejected, not applied')
  assert.equal(attemptPatchStatus({ status: 'REPAIR_FAILED', patchProposal: null }), 'no patch produced')
})

test('only a SUCCESS result exposes a verified patch', () => {
  const attempts = [{ status: 'SUCCESS', patchProposal: proposal }]
  assert.deepEqual(verifiedPatch({ status: 'SUCCESS', attempts }), proposal)
  for (const status of ['REPAIR_FAILED', 'RETRY_EXHAUSTED', 'UNVERIFIED', 'NON_REPAIRABLE']) {
    assert.equal(verifiedPatch({ status, attempts }), null, status)
  }
})

test('failed compilation is described as failed with its exit code and compiler errors', () => {
  assert.equal(describeVerification(failedJavac),
    'failed — exit 1, stage BUILD (build/compilation failed; tests not run): Java compilation (javac) failed.')
  assert.match(errorExcerpt(failedJavac), /code\.java:18: error/)
})

test('test-stage failure distinguishes a passing build from failed tests', () => {
  assert.equal(describeVerification({
    success: false, exitCode: 1, buildPassed: true, testsPassed: false, failureStage: 'TEST',
    failureReason: 'Maven tests verification command failed.',
  }), 'failed — exit 1, stage TEST (build passed; tests failed): Maven tests verification command failed.')
})

test('compile-only success says that no tests were run', () => {
  assert.equal(describeVerification({ success: true, exitCode: 0, buildPassed: true, testsPassed: false }),
    'passed — exit 0, compilation passed (no tests were run)')
  assert.equal(errorExcerpt({ success: true, stdout: 'error-looking text' }), '')
})
