export function ShinyText({ children, className = '' }) {
  return (
    <span className={`self-healing-shiny-text ${className}`.trim()}>
      {children}
    </span>
  )
}
