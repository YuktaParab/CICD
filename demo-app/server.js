import express from 'express'

const app = express()
const port = process.env.PORT || 3000

app.get('/', (_request, response) => {
  response.json({
    name: 'Self-Healing CI/CD Demo App',
    status: 'running',
    message: 'A small application ready for controlled Failure Lab experiments.',
  })
})

app.get('/api/status', (_request, response) => {
  response.json({ status: 'ok' })
})

app.listen(port, () => {
  console.log(`Demo app listening on http://localhost:${port}`)
})
