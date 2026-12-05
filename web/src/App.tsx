import { useEffect, useMemo, useRef, useState } from 'react'
import './App.css'

type FileEntry = {
  name: string
  path: string
  type: 'file' | 'directory'
  isDirectory: boolean
  size: number | null
  mimeType: string
  lastModified: number | null
}

type StorageStatus = {
  selected: boolean
  accessible: boolean
  writable: boolean
  name?: string
}

type ApiEnvelope<T> = {
  success: boolean
  message: string | null
  data: T | null
}

type FilePage = {
  items: FileEntry[]
  offset: number
  limit: number
  total: number
  hasMore?: boolean
  truncated?: boolean
}

type SortKey = 'name' | 'type' | 'size' | 'date'

async function request<T>(url: string, init?: RequestInit): Promise<T> {
  const response = await fetch(url, {
    credentials: 'same-origin',
    ...init,
    headers: {
      ...(init?.body instanceof File ? {} : { 'Content-Type': 'application/json' }),
      ...init?.headers,
    },
  })

  let envelope: ApiEnvelope<T>
  try {
    envelope = (await response.json()) as ApiEnvelope<T>
  } catch {
    throw new Error(`The server returned an invalid response (${response.status}).`)
  }
  if (!response.ok || !envelope.success || envelope.data === null) {
    throw new Error(envelope.message || `Request failed (${response.status}).`)
  }
  return envelope.data
}

function formatSize(bytes: number | null): string {
  if (bytes === null) return '—'
  if (bytes < 1024) return `${bytes} B`
  const units = ['KB', 'MB', 'GB', 'TB']
  let size = bytes
  let unit = -1
  do {
    size /= 1024
    unit += 1
  } while (size >= 1024 && unit < units.length - 1)
  return `${size.toFixed(size < 10 ? 1 : 0)} ${units[unit]}`
}

function formatDate(timestamp: number | null): string {
  if (!timestamp) return '—'
  return new Intl.DateTimeFormat(undefined, {
    dateStyle: 'medium',
    timeStyle: 'short',
  }).format(new Date(timestamp))
}

function queryUrl(endpoint: string, params: Record<string, string | number>): string {
  const query = new URLSearchParams()
  Object.entries(params).forEach(([key, value]) => query.set(key, String(value)))
  return `${endpoint}?${query.toString()}`
}

function App() {
  const [storage, setStorage] = useState<StorageStatus | null>(null)
  const [currentPath, setCurrentPath] = useState('')
  const [searchInput, setSearchInput] = useState('')
  const [activeSearch, setActiveSearch] = useState('')
  const [items, setItems] = useState<FileEntry[]>([])
  const [total, setTotal] = useState(0)
  const [hasMore, setHasMore] = useState(false)
  const [searchTruncated, setSearchTruncated] = useState(false)
  const [rootFolders, setRootFolders] = useState<FileEntry[]>([])
  const [rootRefresh, setRootRefresh] = useState(0)
  const [loading, setLoading] = useState(true)
  const [loadingMore, setLoadingMore] = useState(false)
  const [mutating, setMutating] = useState(false)
  const [error, setError] = useState('')
  const [notice, setNotice] = useState('')
  const [view, setView] = useState<'list' | 'grid'>('list')
  const [sortKey, setSortKey] = useState<SortKey>('name')
  const [sortAscending, setSortAscending] = useState(true)
  const [menuPath, setMenuPath] = useState<string | null>(null)
  const [detailsEntry, setDetailsEntry] = useState<FileEntry | null>(null)
  const uploadInput = useRef<HTMLInputElement>(null)
  const refreshTimer = useRef<number | undefined>(undefined)

  useEffect(() => {
    let active = true
    request<StorageStatus>('/api/v1/storage/status')
      .then((status) => {
        if (active) {
          setStorage(status)
          if (!status.accessible) setLoading(false)
        }
      })
      .catch((cause: unknown) => {
        if (active) setError(errorMessage(cause))
      })
    return () => {
      active = false
      window.clearTimeout(refreshTimer.current)
    }
  }, [])

  useEffect(() => {
    if (!storage?.accessible) return
    let active = true
    const url = activeSearch
      ? queryUrl('/api/v1/files/search', {
          q: activeSearch,
          offset: 0,
          limit: 100,
        })
      : queryUrl('/api/v1/files/list', {
          path: currentPath,
          offset: 0,
          limit: 100,
        })
    request<FilePage>(url)
      .then((page) => {
        if (!active) return
        setItems(page.items)
        setTotal(page.total)
        setHasMore(page.hasMore ?? page.offset + page.items.length < page.total)
        setSearchTruncated(page.truncated ?? false)
      })
      .catch((cause: unknown) => {
        if (!active) return
        setItems([])
        setTotal(0)
        setError(errorMessage(cause))
      })
      .finally(() => {
        if (active) setLoading(false)
      })
    return () => {
      active = false
    }
  }, [storage?.accessible, currentPath, activeSearch])

  useEffect(() => {
    if (!storage?.accessible) return
    let active = true
    request<FilePage>(queryUrl('/api/v1/files/list', { path: '', offset: 0, limit: 200 }))
      .then((page) => {
        if (active) setRootFolders(page.items.filter((item) => item.isDirectory))
      })
      .catch(() => {
        if (active) setRootFolders([])
      })
    return () => {
      active = false
    }
  }, [storage?.accessible, rootRefresh])

  const sortedItems = useMemo(() => {
    return [...items].sort((a, b) => {
      const direction = sortAscending ? 1 : -1
      let comparison = 0
      if (sortKey === 'size') comparison = (a.size ?? -1) - (b.size ?? -1)
      else if (sortKey === 'date') comparison = (a.lastModified ?? 0) - (b.lastModified ?? 0)
      else if (sortKey === 'type') comparison = a.mimeType.localeCompare(b.mimeType)
      else comparison = a.name.localeCompare(b.name, undefined, { numeric: true, sensitivity: 'base' })
      if (a.isDirectory !== b.isDirectory) return a.isDirectory ? -1 : 1
      return comparison * direction
    })
  }, [items, sortAscending, sortKey])

  const pathParts = currentPath ? currentPath.split('/') : []
  const currentLabel = activeSearch
    ? `Search: ${activeSearch}`
    : pathParts[pathParts.length - 1] || storage?.name || 'Shared folder'

  function showNotice(message: string) {
    setNotice(message)
    window.clearTimeout(refreshTimer.current)
    refreshTimer.current = window.setTimeout(() => setNotice(''), 3500)
  }

  function navigate(path: string) {
    setLoading(true)
    setError('')
    setActiveSearch('')
    setSearchInput('')
    setCurrentPath(path)
    setMenuPath(null)
  }

  function submitSearch(event: React.FormEvent<HTMLFormElement>) {
    event.preventDefault()
    setLoading(true)
    setError('')
    setCurrentPath('')
    setActiveSearch(searchInput.trim())
  }

  async function loadMore() {
    if (loadingMore || !hasMore) return
    setLoadingMore(true)
    setError('')
    try {
      const offset = items.length
      const url = activeSearch
        ? queryUrl('/api/v1/files/search', { q: activeSearch, offset, limit: 100 })
        : queryUrl('/api/v1/files/list', { path: currentPath, offset, limit: 100 })
      const page = await request<FilePage>(url)
      setItems((current) => [...current, ...page.items])
      setHasMore(page.hasMore ?? offset + page.items.length < page.total)
      setSearchTruncated(page.truncated ?? false)
    } catch (cause) {
      setError(errorMessage(cause))
    } finally {
      setLoadingMore(false)
    }
  }

  function refresh() {
    setLoading(true)
    setError('')
    const url = activeSearch
      ? queryUrl('/api/v1/files/search', { q: activeSearch, offset: 0, limit: 100 })
      : queryUrl('/api/v1/files/list', { path: currentPath, offset: 0, limit: 100 })
    request<FilePage>(url)
      .then((page) => {
        setItems(page.items)
        setTotal(page.total)
        setHasMore(page.hasMore ?? page.items.length < page.total)
        setSearchTruncated(page.truncated ?? false)
        setError('')
      })
      .catch((cause) => setError(errorMessage(cause)))
      .finally(() => setLoading(false))
  }

  function changeSort(key: SortKey) {
    if (sortKey === key) setSortAscending((ascending) => !ascending)
    else {
      setSortKey(key)
      setSortAscending(true)
    }
  }

  async function createFolder() {
    const name = window.prompt('New folder name')
    if (!name) return
    await mutate('/api/v1/files/create-folder', {
      method: 'POST',
      body: JSON.stringify({ path: currentPath, name }),
    }, 'Folder created.')
  }

  async function uploadFile(file: File | undefined) {
    if (!file) return
    const url = queryUrl('/api/v1/files/upload', {
      path: currentPath,
      name: file.name,
    })
    await mutate(url, {
      method: 'POST',
      headers: { 'Content-Type': file.type || 'application/octet-stream' },
      body: file,
    }, `Uploaded ${file.name}.`)
    if (uploadInput.current) uploadInput.current.value = ''
  }

  async function mutate(url: string, init: RequestInit, successMessage: string) {
    setMutating(true)
    setError('')
    try {
      await request(url, init)
      setRootRefresh((version) => version + 1)
      showNotice(successMessage)
      refresh()
    } catch (cause) {
      setError(errorMessage(cause))
    } finally {
      setMutating(false)
    }
  }

  async function renameEntry(entry: FileEntry) {
    const name = window.prompt('Rename item', entry.name)
    if (!name || name === entry.name) return
    await mutate('/api/v1/files/rename', {
      method: 'POST',
      body: JSON.stringify({ path: entry.path, name }),
    }, 'Item renamed.')
  }

  async function deleteEntry(entry: FileEntry) {
    if (!window.confirm(`Delete “${entry.name}”? This cannot be undone.`)) return
    await mutate('/api/v1/files/delete', {
      method: 'DELETE',
      body: JSON.stringify({ path: entry.path }),
    }, 'Item deleted.')
  }

  async function copyOrMove(entry: FileEntry, action: 'copy' | 'move') {
    const destination = window.prompt(
      `${action === 'copy' ? 'Copy' : 'Move'} to folder path (relative to the selected shared folder)`,
      currentPath,
    )
    if (destination === null) return
    await mutate(`/api/v1/files/${action}`, {
      method: 'POST',
      body: JSON.stringify({ source: entry.path, destination }),
    }, action === 'copy' ? 'Item copied.' : 'Item moved.')
  }

  function downloadUrl(entry: FileEntry): string {
    return queryUrl('/api/v1/files/download', { path: entry.path })
  }

  function renderMenu(entry: FileEntry) {
    if (menuPath !== entry.path) return null
    return (
      <div className="context-menu" role="menu">
        <button role="menuitem" onClick={() => setDetailsEntry(entry)}>Details</button>
        {!entry.isDirectory && (
          <a role="menuitem" href={downloadUrl(entry)} onClick={() => setMenuPath(null)}>
            Download
          </a>
        )}
        {storage?.writable && (
          <>
            <button role="menuitem" onClick={() => void renameEntry(entry)}>Rename</button>
            <button role="menuitem" onClick={() => void copyOrMove(entry, 'copy')}>Make a copy…</button>
            <button role="menuitem" onClick={() => void copyOrMove(entry, 'move')}>Move to…</button>
            <button className="danger-item" role="menuitem" onClick={() => void deleteEntry(entry)}>
              Delete
            </button>
          </>
        )}
      </div>
    )
  }

  return (
    <div className="app-shell" onClick={() => menuPath && setMenuPath(null)}>
      <aside className="sidebar">
        <a className="brand" href="/" aria-label="DroidFile Server home">
          <span className="brand-icon" aria-hidden="true">D</span>
          <span>DroidFile <small>SERVER</small></span>
        </a>
        <div className="sidebar-label">WORKSPACE</div>
        <button className={`nav-item ${!activeSearch && !currentPath ? 'selected' : ''}`} onClick={() => navigate('')}>
          <span className="nav-glyph">▣</span> All files
        </button>
        <div className="sidebar-label folder-label">SHARED FOLDERS</div>
        <div className="sidebar-folders">
          {rootFolders.map((folder) => (
            <button
              className={`nav-item ${currentPath === folder.path ? 'selected' : ''}`}
              key={folder.path}
              onClick={() => navigate(folder.path)}
              title={folder.name}
            >
              <span className="nav-glyph">▱</span><span className="nav-text">{folder.name}</span>
            </button>
          ))}
          {storage?.accessible && rootFolders.length === 0 && (
            <p className="sidebar-empty">No folders in this location</p>
          )}
        </div>
        <div className="sidebar-footer">
          <span className={`connection-dot ${storage?.accessible ? 'online' : ''}`} />
          <span>{storage?.accessible ? 'Connected to phone' : 'Storage not connected'}</span>
          <small>{storage?.name || 'DroidFile Server'}</small>
        </div>
      </aside>

      <main className="main-panel">
        <header className="topbar">
          <form className="search-box" onSubmit={submitSearch}>
            <span aria-hidden="true">⌕</span>
            <input
              aria-label="Search files"
              placeholder="Search files and folders"
              value={searchInput}
              onChange={(event) => setSearchInput(event.target.value)}
            />
            {searchInput && (
              <button type="button" className="clear-search" onClick={() => {
                setLoading(true)
                setError('')
                setSearchInput('')
                setActiveSearch('')
              }} aria-label="Clear search">×</button>
            )}
          </form>
          <div className="topbar-meta">
            <span className={`connection-dot ${storage?.accessible ? 'online' : ''}`} />
            <span>{storage?.accessible ? 'Phone connected' : 'Waiting for storage'}</span>
          </div>
        </header>

        <section className="workspace">
          <div className="page-heading">
            <div>
              <div className="breadcrumbs" aria-label="Breadcrumb">
                <button onClick={() => navigate('')}>Shared folder</button>
                {!activeSearch && pathParts.map((part, index) => {
                  const path = pathParts.slice(0, index + 1).join('/')
                  return (
                    <span className="breadcrumb-segment" key={path}>
                      <span className="breadcrumb-divider">/</span>
                      <button onClick={() => navigate(path)}>{part}</button>
                    </span>
                  )
                })}
              </div>
              <h1>{currentLabel}</h1>
              <p className="item-count">
                {loading ? 'Loading files…' : `${total} ${total === 1 ? 'item' : 'items'}`}
                {activeSearch ? ' found' : ''}
              </p>
            </div>
            <div className="toolbar">
              <button className="icon-button" title="Refresh" aria-label="Refresh" onClick={refresh}>
                ↻
              </button>
              <div className="view-toggle" aria-label="View mode">
                <button className={view === 'list' ? 'active' : ''} onClick={() => setView('list')} title="List view">☷</button>
                <button className={view === 'grid' ? 'active' : ''} onClick={() => setView('grid')} title="Grid view">▦</button>
              </div>
              {storage?.writable && (
                <>
                  <button className="secondary-button" disabled={mutating} onClick={() => void createFolder()}>
                    <span>＋</span> New folder
                  </button>
                  <button className="primary-button" disabled={mutating} onClick={() => uploadInput.current?.click()}>
                    <span>↑</span> Upload
                  </button>
                  <input
                    ref={uploadInput}
                    className="visually-hidden"
                    type="file"
                    onChange={(event) => void uploadFile(event.target.files?.[0])}
                  />
                </>
              )}
            </div>
          </div>

          {!storage?.accessible && !loading && (
            <div className="empty-state storage-empty">
              <div className="empty-icon">▱</div>
              <h2>{storage?.selected ? 'Storage permission unavailable' : 'Choose a shared folder'}</h2>
              <p>
                Open DroidFile Server on your phone and choose a shared-storage folder.
                The browser can only access that folder and its children.
              </p>
            </div>
          )}

          {error && (
            <div className="error-banner" role="alert">
              <span>{error}</span>
              <button onClick={() => setError('')} aria-label="Dismiss error">×</button>
            </div>
          )}
          {notice && <div className="notice-banner" role="status">{notice}</div>}

          {loading && storage?.accessible && (
            <div className="loading-state"><span className="spinner" /> Loading shared files…</div>
          )}

          {!loading && storage?.accessible && !error && sortedItems.length === 0 && (
            <div className="empty-state">
              <div className="empty-icon">▱</div>
              <h2>{activeSearch ? 'No matching items' : 'This folder is empty'}</h2>
              <p>{activeSearch ? 'Try another search term.' : 'Upload a file or create a folder to get started.'}</p>
            </div>
          )}

          {!loading && sortedItems.length > 0 && (
            <div className={`file-table ${view === 'grid' ? 'grid-view' : ''}`}>
              {view === 'list' ? (
                <>
                  <div className="table-head">
                    <button className="name-col" onClick={() => changeSort('name')}>Name {sortKey === 'name' && <span>{sortAscending ? '↑' : '↓'}</span>}</button>
                    <button className="type-col" onClick={() => changeSort('type')}>Type {sortKey === 'type' && <span>{sortAscending ? '↑' : '↓'}</span>}</button>
                    <button className="size-col" onClick={() => changeSort('size')}>Size {sortKey === 'size' && <span>{sortAscending ? '↑' : '↓'}</span>}</button>
                    <button className="date-col" onClick={() => changeSort('date')}>Modified {sortKey === 'date' && <span>{sortAscending ? '↑' : '↓'}</span>}</button>
                    <span className="actions-col" />
                  </div>
                  {sortedItems.map((entry) => (
                    <div className="file-row" key={entry.path} onDoubleClick={() => entry.isDirectory ? navigate(entry.path) : setDetailsEntry(entry)}>
                      <button className="file-name name-col" onClick={() => entry.isDirectory ? navigate(entry.path) : setDetailsEntry(entry)}>
                        <FileIcon entry={entry} />
                        <span className="file-title">{entry.name}</span>
                      </button>
                      <span className="type-col">{entry.isDirectory ? 'Folder' : entry.mimeType}</span>
                      <span className="size-col">{entry.isDirectory ? '—' : formatSize(entry.size)}</span>
                      <span className="date-col">{formatDate(entry.lastModified)}</span>
                      <span className="actions-col action-cell">
                        <button className="more-button" aria-label={`Actions for ${entry.name}`} onClick={(event) => {
                          event.stopPropagation()
                          setMenuPath(menuPath === entry.path ? null : entry.path)
                        }}>•••</button>
                        {renderMenu(entry)}
                      </span>
                    </div>
                  ))}
                </>
              ) : (
                <div className="file-grid">
                  {sortedItems.map((entry) => (
                    <article className="file-card" key={entry.path}>
                      <button className="card-open" onClick={() => entry.isDirectory ? navigate(entry.path) : setDetailsEntry(entry)}>
                        <FileIcon entry={entry} large />
                        <span className="file-title">{entry.name}</span>
                        <small>{entry.isDirectory ? 'Folder' : formatSize(entry.size)}</small>
                      </button>
                      <div className="card-actions">
                        {!entry.isDirectory && <a href={downloadUrl(entry)} aria-label={`Download ${entry.name}`}>↓</a>}
                        <button aria-label={`Details for ${entry.name}`} onClick={() => setDetailsEntry(entry)}>ⓘ</button>
                        <button aria-label={`Actions for ${entry.name}`} onClick={() => setMenuPath(menuPath === entry.path ? null : entry.path)}>•••</button>
                        {renderMenu(entry)}
                      </div>
                    </article>
                  ))}
                </div>
              )}
            </div>
          )}

          {hasMore && !loading && (
            <button className="load-more" disabled={loadingMore} onClick={() => void loadMore()}>
              {loadingMore ? 'Loading…' : 'Load more'}
            </button>
          )}
          {searchTruncated && <p className="truncated-note">Search stopped after scanning 20,000 items. Narrow the search by opening a folder.</p>}
        </section>
      </main>

      {detailsEntry && (
        <div className="modal-backdrop" onMouseDown={(event) => {
          if (event.target === event.currentTarget) setDetailsEntry(null)
        }}>
          <section className="details-dialog" role="dialog" aria-modal="true" aria-labelledby="details-title">
            <div className="dialog-heading">
              <div><FileIcon entry={detailsEntry} /><h2 id="details-title">Item details</h2></div>
              <button className="close-button" onClick={() => setDetailsEntry(null)} aria-label="Close details">×</button>
            </div>
            <dl>
              <dt>Name</dt><dd>{detailsEntry.name}</dd>
              <dt>Location</dt><dd className="path-value">{detailsEntry.path || 'Shared folder root'}</dd>
              <dt>Kind</dt><dd>{detailsEntry.isDirectory ? 'Folder' : detailsEntry.mimeType}</dd>
              <dt>Size</dt><dd>{detailsEntry.isDirectory ? '—' : formatSize(detailsEntry.size)}</dd>
              <dt>Modified</dt><dd>{formatDate(detailsEntry.lastModified)}</dd>
            </dl>
            <div className="dialog-actions">
              {!detailsEntry.isDirectory && <a className="primary-button" href={downloadUrl(detailsEntry)}>Download</a>}
              <button className="secondary-button" onClick={() => setDetailsEntry(null)}>Done</button>
            </div>
          </section>
        </div>
      )}
    </div>
  )
}

function FileIcon({ entry, large = false }: { entry: FileEntry; large?: boolean }) {
  const type = entry.isDirectory ? 'folder' : entry.mimeType.startsWith('image/') ? 'image' : 'file'
  return <span className={`file-icon ${type} ${large ? 'large' : ''}`} aria-hidden="true">
    {type === 'folder' ? '▰' : type === 'image' ? '▧' : '▤'}
  </span>
}

function errorMessage(cause: unknown): string {
  return cause instanceof Error ? cause.message : 'The request could not be completed.'
}

export default App
