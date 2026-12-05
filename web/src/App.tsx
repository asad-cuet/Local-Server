import './App.css'

function App() {
  return (
    <main className="scaffold">
      <div className="brand-mark" aria-hidden="true">
        <svg viewBox="0 0 24 24" fill="none">
          <path
            d="M3 7.5A1.5 1.5 0 0 1 4.5 6h5l2 2h8A1.5 1.5 0 0 1 21 9.5v9a1.5 1.5 0 0 1-1.5 1.5h-15A1.5 1.5 0 0 1 3 18.5v-11Z"
            stroke="currentColor"
            strokeWidth="1.7"
            strokeLinejoin="round"
          />
        </svg>
      </div>
      <p className="eyebrow">DroidFile Server</p>
      <h1>Browser workspace</h1>
      <p className="description">
        The file manager will be available when the Android server is
        implemented.
      </p>
      <p className="status">
        <span className="status-dot" />
        Phase 1 scaffold · No server connection
      </p>
    </main>
  )
}

export default App
