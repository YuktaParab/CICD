import { ArrowRight, Menu, X } from 'lucide-react'
import { useState } from 'react'
import { ShinyText } from './ShinyText.jsx'
import './self-healing-hero.css'

const VIDEO_URL = 'https://d8j0ntlcm91z4.cloudfront.net/user_38xzZboKViGWJOttwIXH07lWA1P/hf_20260328_105406_16f4600d-7a92-4292-b96e-b19156c7830a.mp4'

const navigationItems = [
  ['Home', '#hero'],
  ['Overview', '#overview'],
  ['Pipeline', '#pipeline'],
  ['Root Cause Analysis', '#root-cause-analysis'],
  ['Repair Engine', '#repair-engine'],
  ['Verification', '#verification'],
  ['Contact', '#contact'],
]

function Logo() {
  return (
    <a className="self-healing-logo" href="#hero" aria-label="Self-Healing CI/CD home">
      <span className="self-healing-logo-mark" aria-hidden="true">
        <span />
      </span>
      <span>Self-Healing CI/CD</span>
    </a>
  )
}

export function SelfHealingHero() {
  const [menuOpen, setMenuOpen] = useState(false)

  const closeMenu = () => setMenuOpen(false)

  return (
    <main className="self-healing-hero" id="hero">
      <video
        className="self-healing-hero-video"
        autoPlay
        loop
        muted
        playsInline
        aria-hidden="true"
        src={VIDEO_URL}
      />
      <div className="self-healing-hero-overlay" aria-hidden="true" />

      <div className="self-healing-hero-content">
        <header className="self-healing-header">
          <Logo />

          <nav className="self-healing-desktop-nav" aria-label="Primary navigation">
            {navigationItems.map(([label, href]) => (
              <a key={label} href={href}>{label}</a>
            ))}
          </nav>

          <button
            className="self-healing-menu-toggle"
            type="button"
            aria-expanded={menuOpen}
            aria-controls="self-healing-mobile-nav"
            aria-label={menuOpen ? 'Close navigation menu' : 'Open navigation menu'}
            onClick={() => setMenuOpen((open) => !open)}
          >
            {menuOpen ? <X size={22} strokeWidth={1.8} /> : <Menu size={22} strokeWidth={1.8} />}
          </button>
        </header>

        <div
          className={`self-healing-mobile-nav${menuOpen ? ' is-open' : ''}`}
          id="self-healing-mobile-nav"
          aria-hidden={!menuOpen}
        >
          {navigationItems.map(([label, href]) => (
            <a key={label} href={href} tabIndex={menuOpen ? 0 : -1} onClick={closeMenu}>
              {label}
            </a>
          ))}
        </div>

        <section className="self-healing-overview" id="overview" aria-label="Platform overview">
          <p>
            An intelligent platform that transforms CI/CD failures into verified repairs through
            automated root cause analysis and controlled self-healing.
          </p>
          <p>Detect. Diagnose. Repair. Verify.</p>
        </section>

        <section className="self-healing-hero-center" id="pipeline">
          <p className="self-healing-eyebrow">Intelligent automation for modern development</p>
          <h1>
            <span>Self-Healing</span>
            <ShinyText>CI/CD Platform.</ShinyText>
          </h1>
          <p className="self-healing-description">
            Detect build failures, identify root causes, generate corrective patches, and validate
            repairs in an isolated execution environment.
          </p>
          <a className="self-healing-cta" href="#repair-engine">
            Explore the Platform
            <ArrowRight className="self-healing-cta-arrow" size={19} strokeWidth={1.8} aria-hidden="true" />
          </a>
        </section>

        <div className="self-healing-screen-reader-sections" aria-hidden="true">
          <span id="root-cause-analysis" />
          <span id="verification" />
          <span id="contact" />
        </div>
      </div>
    </main>
  )
}
