import { useCallback, useEffect, useMemo, useRef, useState } from 'react'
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

type SortOption =
  | 'newest'
  | 'oldest'
  | 'name-asc'
  | 'name-desc'
  | 'largest'
  | 'smallest'

type WorkspacePage = 'files' | 'camera'

function isImageEntry(entry: FileEntry): boolean {
  return !entry.isDirectory && entry.mimeType.toLowerCase().startsWith('image/')
}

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
  if (timestamp === null) return '—'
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
  const [activePage, setActivePage] = useState<WorkspacePage>('files')
  const [sortOption, setSortOption] = useState<SortOption>('newest')
  const [menuPath, setMenuPath] = useState<string | null>(null)
  const [detailsEntry, setDetailsEntry] = useState<FileEntry | null>(null)
  const [previewEntry, setPreviewEntry] = useState<FileEntry | null>(null)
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
          sort: sortOption,
        })
      : queryUrl('/api/v1/files/list', {
          path: currentPath,
          offset: 0,
          limit: 100,
          sort: sortOption,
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
  }, [storage?.accessible, currentPath, activeSearch, sortOption])

  useEffect(() => {
    if (!storage?.accessible) return
    let active = true
    request<FilePage>(queryUrl('/api/v1/files/list', {
      path: '',
      offset: 0,
      limit: 200,
      sort: sortOption,
    }))
      .then((page) => {
        if (active) setRootFolders(page.items.filter((item) => item.isDirectory))
      })
      .catch(() => {
        if (active) setRootFolders([])
      })
    return () => {
      active = false
    }
  }, [storage?.accessible, rootRefresh, sortOption])

  const sortedItems = items
  const previewItems = useMemo(
    () => sortedItems.filter(isImageEntry),
    [sortedItems],
  )
  const previewIndex = previewItems.findIndex(
    (entry) => entry.path === previewEntry?.path,
  )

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
    setActivePage('files')
    setLoading(true)
    setError('')
    setActiveSearch('')
    setSearchInput('')
    setCurrentPath(path)
    setMenuPath(null)
  }

  function submitSearch(event: React.FormEvent<HTMLFormElement>) {
    event.preventDefault()
    setActivePage('files')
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
        ? queryUrl('/api/v1/files/search', {
            q: activeSearch,
            offset,
            limit: 100,
            sort: sortOption,
          })
        : queryUrl('/api/v1/files/list', {
            path: currentPath,
            offset,
            limit: 100,
            sort: sortOption,
          })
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
      ? queryUrl('/api/v1/files/search', {
          q: activeSearch,
          offset: 0,
          limit: 100,
          sort: sortOption,
        })
      : queryUrl('/api/v1/files/list', {
          path: currentPath,
          offset: 0,
          limit: 100,
          sort: sortOption,
        })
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

  function changeSort(option: SortOption) {
    if (option === sortOption) return
    setItems([])
    setLoading(true)
    setError('')
    setSortOption(option)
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

  function openEntry(entry: FileEntry) {
    if (entry.isDirectory) navigate(entry.path)
    else if (isImageEntry(entry)) setPreviewEntry(entry)
    else setDetailsEntry(entry)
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
        <button className={`nav-item ${activePage === 'files' && !activeSearch && !currentPath ? 'selected' : ''}`} onClick={() => navigate('')}>
          <span className="nav-glyph">▣</span> All files
        </button>
        <button
          className={`nav-item ${activePage === 'camera' ? 'selected' : ''}`}
          onClick={() => setActivePage('camera')}
        >
          <span className="nav-glyph">◉</span><span className="nav-text">Live Camera</span>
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
        {activePage === 'camera' ? (
          <LiveCamera />
        ) : (
          <>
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
              <select
                className="sort-select"
                aria-label="Sort order"
                value={sortOption}
                onChange={(event) => changeSort(event.currentTarget.value as SortOption)}
              >
                <option value="newest">Newest first</option>
                <option value="oldest">Oldest first</option>
                <option value="name-asc">Name A–Z</option>
                <option value="name-desc">Name Z–A</option>
                <option value="largest">Largest first</option>
                <option value="smallest">Smallest first</option>
              </select>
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
                    <button className="name-col" onClick={() => changeSort(sortOption === 'name-asc' ? 'name-desc' : 'name-asc')}>
                      Name {sortOption === 'name-asc' ? <span>↑</span> : sortOption === 'name-desc' ? <span>↓</span> : null}
                    </button>
                    <span className="type-col">Type</span>
                    <button className="size-col" onClick={() => changeSort(sortOption === 'largest' ? 'smallest' : 'largest')}>
                      Size {sortOption === 'largest' ? <span>↓</span> : sortOption === 'smallest' ? <span>↑</span> : null}
                    </button>
                    <button className="date-col" onClick={() => changeSort(sortOption === 'newest' ? 'oldest' : 'newest')}>
                      Modified {sortOption === 'newest' ? <span>↓</span> : sortOption === 'oldest' ? <span>↑</span> : null}
                    </button>
                    <span className="actions-col" />
                  </div>
                  {sortedItems.map((entry) => (
                    <div className="file-row" key={entry.path} onDoubleClick={() => openEntry(entry)}>
                      <button className="file-name name-col" onClick={() => openEntry(entry)}>
                        {isImageEntry(entry)
                          ? <FileThumbnail entry={entry} />
                          : <FileIcon entry={entry} />}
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
                      <button className="card-open" onClick={() => openEntry(entry)}>
                        {isImageEntry(entry)
                          ? <FileThumbnail entry={entry} large />
                          : <FileIcon entry={entry} large />}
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
          </>
        )}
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
      {previewEntry && previewIndex >= 0 && (
        <ImagePreview
          entry={previewEntry}
          previous={previewIndex > 0 ? () => setPreviewEntry(previewItems[previewIndex - 1]) : undefined}
          next={previewIndex < previewItems.length - 1 ? () => setPreviewEntry(previewItems[previewIndex + 1]) : undefined}
          onClose={() => setPreviewEntry(null)}
        />
      )}
    </div>
  )
}

type CameraStatus = {
  available: boolean
  armed: boolean
  permissionGranted: boolean
  appVisible: boolean
  state: string
  message: string | null
}

type CameraSessionResponse = {
  sessionId: string
  sdp: string
  type: 'answer'
}

type CameraCandidatesResponse = {
  candidates: RTCIceCandidateInit[]
  next: number
  complete: boolean
}

function LiveCamera() {
  const [cameraStatus, setCameraStatus] = useState<CameraStatus | null>(null)
  const [facing, setFacing] = useState<'front' | 'rear'>('rear')
  const [quality, setQuality] = useState<'480p' | '720p' | '1080p'>('720p')
  const [connectionStatus, setConnectionStatus] = useState('Idle')
  const [error, setError] = useState('')
  const [isStreamingActive, setIsStreamingActive] = useState(false)
  const videoRef = useRef<HTMLVideoElement>(null)
  const peerRef = useRef<RTCPeerConnection | null>(null)
  const mountedRef = useRef(false)
  const sessionIdRef = useRef<string | null>(null)
  const candidateOffsetRef = useRef(0)
  const localCandidatesRef = useRef<RTCIceCandidateInit[]>([])
  const localCandidateFlushRef = useRef<Promise<void>>(Promise.resolve())
  const candidatePollRef = useRef<number | undefined>(undefined)
  const retryTimerRef = useRef<number | undefined>(undefined)
  const connectionDropTimerRef = useRef<number | undefined>(undefined)
  const retryCountRef = useRef(0)
  const startAttemptRef = useRef(0)
  const startStreamRef = useRef<(retry?: boolean) => Promise<void>>(async () => {})

  const refreshCameraStatus = useCallback(async () => {
    try {
      setCameraStatus(await request<CameraStatus>('/api/v1/camera/status'))
    } catch (cause) {
      setError(errorMessage(cause))
    }
  }, [])

  const sendLocalCandidates = useCallback((peer: RTCPeerConnection) => {
    localCandidateFlushRef.current = localCandidateFlushRef.current.then(async () => {
      while (peerRef.current === peer && sessionIdRef.current && localCandidatesRef.current.length) {
        const batch = localCandidatesRef.current.splice(0, 16)
        await request(`/api/v1/camera/session/${sessionIdRef.current}/candidates`, {
          method: 'POST',
          body: JSON.stringify({ candidates: batch }),
        })
      }
    }).catch((cause: unknown) => {
      if (peerRef.current === peer) setError(errorMessage(cause))
    })
  }, [])

  const stopStream = useCallback(async (showErrors: boolean) => {
    startAttemptRef.current += 1
    window.clearTimeout(candidatePollRef.current)
    window.clearTimeout(retryTimerRef.current)
    window.clearTimeout(connectionDropTimerRef.current)
    retryTimerRef.current = undefined
    const peer = peerRef.current
    const sessionId = sessionIdRef.current
    peerRef.current = null
    sessionIdRef.current = null
    localCandidatesRef.current = []
    if (peer) {
      peer.ontrack = null
      peer.onicecandidate = null
      peer.onconnectionstatechange = null
      peer.close()
    }
    if (videoRef.current) videoRef.current.srcObject = null
    setIsStreamingActive(false)
    if (sessionId) {
      try {
        await request(`/api/v1/camera/session/${sessionId}`, { method: 'DELETE' })
      } catch (cause) {
        if (showErrors) setError(errorMessage(cause))
      }
    }
    setConnectionStatus('Idle')
  }, [])

  const scheduleReconnect = useCallback(() => {
    if (retryTimerRef.current !== undefined) return
    if (retryCountRef.current >= 3) {
      setConnectionStatus('Reconnect failed')
      setError('The camera connection could not be restored. Press Start to try again.')
      return
    }
    const delay = 1000 * (2 ** retryCountRef.current)
    retryCountRef.current += 1
    setConnectionStatus('Reconnecting')
    retryTimerRef.current = window.setTimeout(() => {
      retryTimerRef.current = undefined
      void startStreamRef.current(true)
    }, delay)
  }, [])

  const startStream = useCallback(async (retry = false) => {
    if (peerRef.current) return
    const attempt = ++startAttemptRef.current
    setError('')
    setConnectionStatus(retry ? 'Reconnecting' : 'Starting')
    setIsStreamingActive(true)
    try {
      const currentStatus = await request<CameraStatus>('/api/v1/camera/status')
      setCameraStatus(currentStatus)
      if (!mountedRef.current || startAttemptRef.current !== attempt) return
      if (!currentStatus.armed || !currentStatus.permissionGranted || !currentStatus.appVisible) {
        throw new Error(
          currentStatus.message ||
          'Open Live Camera in the Android app, grant camera permission, and keep it visible.',
        )
      }
      const peer = new RTCPeerConnection({ iceServers: [] })
      peerRef.current = peer
      setIsStreamingActive(true)
      peer.addTransceiver('video', { direction: 'recvonly' })
      peer.ontrack = (event) => {
        if (videoRef.current) {
          videoRef.current.srcObject = event.streams[0] ?? new MediaStream([event.track])
        }
      }
      peer.onicecandidate = (event) => {
        if (event.candidate) {
          localCandidatesRef.current.push(event.candidate.toJSON())
          if (sessionIdRef.current) sendLocalCandidates(peer)
        }
      }
      peer.onconnectionstatechange = () => {
        if (peerRef.current !== peer) return
        if (peer.connectionState === 'connected') {
          window.clearTimeout(connectionDropTimerRef.current)
          connectionDropTimerRef.current = undefined
          retryCountRef.current = 0
          setConnectionStatus('Live')
          setError('')
        } else if (peer.connectionState === 'disconnected') {
          setConnectionStatus('Reconnecting')
          window.clearTimeout(connectionDropTimerRef.current)
          connectionDropTimerRef.current = window.setTimeout(() => {
            connectionDropTimerRef.current = undefined
            if (peerRef.current === peer && peer.connectionState === 'disconnected') {
              void stopStream(false).then(scheduleReconnect)
            }
          }, 3000)
        } else if (peer.connectionState === 'failed') {
          void stopStream(false).then(scheduleReconnect)
        } else if (peer.connectionState === 'connecting') {
          setConnectionStatus(retry ? 'Reconnecting' : 'Connecting')
        }
      }

      const offer = await peer.createOffer()
      await peer.setLocalDescription(offer)
      if (!mountedRef.current || startAttemptRef.current !== attempt ||
        peerRef.current !== peer
      ) {
        peer.close()
        if (peerRef.current === peer) peerRef.current = null
        return
      }
      const session = await request<CameraSessionResponse>('/api/v1/camera/session', {
        method: 'POST',
        body: JSON.stringify({
          sdp: peer.localDescription?.sdp,
          facing,
          quality,
        }),
      })
      if (!mountedRef.current || startAttemptRef.current !== attempt ||
        peerRef.current !== peer
      ) {
        await request(`/api/v1/camera/session/${session.sessionId}`, { method: 'DELETE' })
        return
      }
      sessionIdRef.current = session.sessionId
      await peer.setRemoteDescription({ type: session.type, sdp: session.sdp })
      sendLocalCandidates(peer)
      setConnectionStatus(retry ? 'Reconnecting' : 'Connecting')

      const pollCandidates = async () => {
        if (peerRef.current !== peer || !sessionIdRef.current) return
        try {
          const candidates = await request<CameraCandidatesResponse>(
            queryUrl(`/api/v1/camera/session/${session.sessionId}/candidates`, {
              after: candidateOffsetRef.current,
            }),
          )
          candidateOffsetRef.current = candidates.next
          for (const candidate of candidates.candidates) {
            await peer.addIceCandidate(candidate)
          }
          if (candidates.complete && peer.connectionState === 'failed') {
            void stopStream(false).then(scheduleReconnect)
            return
          }
          if (candidates.complete) return
        } catch (cause) {
          if (peerRef.current === peer) {
            setError(errorMessage(cause))
            void stopStream(false).then(scheduleReconnect)
            return
          }
        }
        if (peerRef.current === peer) {
          candidatePollRef.current = window.setTimeout(() => void pollCandidates(), 350)
        }
      }
      candidateOffsetRef.current = 0
      void pollCandidates()
    } catch (cause) {
      if (startAttemptRef.current !== attempt) return
      if (peerRef.current) await stopStream(false)
      else setIsStreamingActive(false)
      setConnectionStatus(retry ? 'Reconnect failed' : 'Unavailable')
      setError(errorMessage(cause))
      if (retry && retryCountRef.current < 3) scheduleReconnect()
    }
  }, [facing, quality, scheduleReconnect, sendLocalCandidates, stopStream])

  useEffect(() => {
    startStreamRef.current = startStream
  }, [startStream])

  useEffect(() => {
    mountedRef.current = true
    const initialRequest = window.setTimeout(() => void refreshCameraStatus(), 0)
    const timer = window.setInterval(() => void refreshCameraStatus(), 1500)
    return () => {
      mountedRef.current = false
      window.clearTimeout(initialRequest)
      window.clearInterval(timer)
      void stopStream(false)
    }
  }, [refreshCameraStatus, stopStream])

  async function applySettings() {
    if (!peerRef.current) return
    const shouldRestart = true
    await stopStream(true)
    if (shouldRestart) await startStream()
  }

  async function toggleFullscreen() {
    const video = videoRef.current
    if (!video) return
    try {
      if (document.fullscreenElement) await document.exitFullscreen()
      else await video.requestFullscreen()
    } catch (cause) {
      setError(errorMessage(cause))
    }
  }

  const ready = Boolean(
    cameraStatus?.available &&
    cameraStatus.armed &&
    cameraStatus.permissionGranted &&
    cameraStatus.appVisible,
  )

  return (
    <>
      <header className="topbar camera-topbar">
        <div className="camera-breadcrumb">Device tools <span>/</span> Live Camera</div>
        <div className="topbar-meta">
          <span className={`connection-dot ${connectionStatus === 'Live' ? 'online' : ''}`} />
          <span>{connectionStatus}</span>
        </div>
      </header>
      <section className="workspace camera-workspace">
        <div className="page-heading camera-heading">
          <div>
            <div className="breadcrumbs">Authenticated peer-to-peer video</div>
            <h1>Live Camera</h1>
            <p className="item-count">
              {cameraStatus?.message || 'Keep Live Camera enabled in the Android app while viewing this stream.'}
            </p>
          </div>
          <div className="camera-controls">
            <label>
              Camera
              <select value={facing} onChange={(event) => setFacing(event.currentTarget.value as 'front' | 'rear')}>
                <option value="rear">Rear camera</option>
                <option value="front">Front camera</option>
              </select>
            </label>
            <label>
              Quality
              <select value={quality} onChange={(event) => setQuality(event.currentTarget.value as '480p' | '720p' | '1080p')}>
                <option value="480p">480p</option>
                <option value="720p">720p</option>
                <option value="1080p">1080p</option>
              </select>
            </label>
            {isStreamingActive && (
              <button className="secondary-button" onClick={() => void applySettings()}>Apply settings</button>
            )}
          </div>
        </div>
        {!ready && (
          <div className="camera-guidance" role="status">
            <strong>Camera is not available yet</strong>
            <span>
              Open Calculator on the phone, enter <code>723427=</code>, choose <b>Enable Live Camera</b>,
              grant camera permission, and keep the app in the foreground.
            </span>
          </div>
        )}
        {error && <div className="error-banner" role="alert">{error}</div>}
        <div className="camera-player-card">
          <div className={`camera-player ${connectionStatus === 'Live' ? 'camera-live' : ''}`}>
            <video ref={videoRef} autoPlay muted playsInline />
            {connectionStatus !== 'Live' && (
              <div className="camera-placeholder">
                <span className="camera-placeholder-icon">◉</span>
                <strong>{connectionStatus === 'Idle' ? 'Stream is stopped' : connectionStatus}</strong>
                <span>Video is sent directly over WebRTC; no recordings are created.</span>
              </div>
            )}
            {connectionStatus === 'Live' && <span className="live-indicator"><i /> LIVE</span>}
          </div>
          <div className="camera-player-footer">
            <span>{connectionStatus === 'Live' ? `Live · ${facing} · ${quality}` : 'No video is being transmitted'}</span>
            <div>
              <button className="secondary-button" disabled={connectionStatus !== 'Live'} onClick={() => void toggleFullscreen()}>
                Full screen
              </button>
              {isStreamingActive
                ? <button className="secondary-button camera-stop" onClick={() => void stopStream(true)}>Stop stream</button>
                : <button className="primary-button" disabled={!ready} onClick={() => {
                    retryCountRef.current = 0
                    void startStream()
                  }}>Start stream</button>}
            </div>
          </div>
        </div>
      </section>
    </>
  )
}

function FileThumbnail({
  entry,
  large = false,
}: {
  entry: FileEntry
  large?: boolean
}) {
  const containerRef = useRef<HTMLSpanElement>(null)
  const [visible, setVisible] = useState(
    () => typeof IntersectionObserver === 'undefined',
  )
  const [imageUrl, setImageUrl] = useState<string | null>(null)
  const [failed, setFailed] = useState(false)

  useEffect(() => {
    if (visible) return
    const container = containerRef.current
    if (!container) return
    const observer = new IntersectionObserver(
      ([observation]) => {
        if (observation.isIntersecting) {
          setVisible(true)
          observer.disconnect()
        }
      },
      { rootMargin: '120px' },
    )
    observer.observe(container)
    return () => observer.disconnect()
  }, [visible])

  useEffect(() => {
    if (!visible) return
    const controller = new AbortController()
    let objectUrl: string | null = null
    fetch(queryUrl('/api/v1/files/thumbnail', { path: entry.path, size: large ? 256 : 96 }), {
      credentials: 'same-origin',
      signal: controller.signal,
    })
      .then((response) => {
        if (!response.ok) throw new Error(`Thumbnail request failed (${response.status}).`)
        return response.blob()
      })
      .then((blob) => {
        if (!blob.type.startsWith('image/')) throw new Error('The server returned an invalid thumbnail.')
        objectUrl = URL.createObjectURL(blob)
        setImageUrl(objectUrl)
      })
      .catch(() => {
        if (!controller.signal.aborted) setFailed(true)
      })
    return () => {
      controller.abort()
      if (objectUrl) URL.revokeObjectURL(objectUrl)
    }
  }, [entry.path, large, visible])

  return (
    <span ref={containerRef} className={`thumbnail-frame ${large ? 'large' : ''}`}>
      {imageUrl
        ? <img className="thumbnail-image" src={imageUrl} alt="" loading="lazy" decoding="async" />
        : failed
          ? <FileIcon entry={entry} large={large} />
          : <span className="thumbnail-placeholder" aria-label="Loading image preview"><span className="spinner" /></span>}
    </span>
  )
}

function ImagePreview({
  entry,
  previous,
  next,
  onClose,
}: {
  entry: FileEntry
  previous?: () => void
  next?: () => void
  onClose: () => void
}) {
  const [loadState, setLoadState] = useState<{
    path: string
    imageUrl?: string
    failed: boolean
    dimensions?: { width: number; height: number }
  } | null>(null)
  const currentLoad = loadState?.path === entry.path ? loadState : null

  useEffect(() => {
    const controller = new AbortController()
    let objectUrl: string | null = null
    fetch(queryUrl('/api/v1/files/preview', { path: entry.path }), {
      credentials: 'same-origin',
      signal: controller.signal,
    })
      .then((response) => {
        if (!response.ok) throw new Error(`Image preview request failed (${response.status}).`)
        return response.blob()
      })
      .then((blob) => {
        if (!blob.type.startsWith('image/')) throw new Error('The server returned an invalid image.')
        objectUrl = URL.createObjectURL(blob)
        setLoadState({ path: entry.path, imageUrl: objectUrl, failed: false })
      })
      .catch(() => {
        if (!controller.signal.aborted) setLoadState({ path: entry.path, failed: true })
      })
    return () => {
      controller.abort()
      if (objectUrl) URL.revokeObjectURL(objectUrl)
    }
  }, [entry.path])

  useEffect(() => {
    function handleKey(event: KeyboardEvent) {
      if (event.key === 'Escape') onClose()
      else if (event.key === 'ArrowLeft') previous?.()
      else if (event.key === 'ArrowRight') next?.()
    }
    window.addEventListener('keydown', handleKey)
    return () => window.removeEventListener('keydown', handleKey)
  }, [next, onClose, previous])

  return (
    <div className="modal-backdrop preview-backdrop" onMouseDown={(event) => {
      if (event.target === event.currentTarget) onClose()
    }}>
      <section className="preview-dialog" role="dialog" aria-modal="true" aria-label={`Image preview: ${entry.name}`}>
        <header className="preview-header">
          <div className="preview-file-info">
            <strong title={entry.name}>{entry.name}</strong>
            <span>
              {formatSize(entry.size)}
              {currentLoad?.dimensions
                ? ` · ${currentLoad.dimensions.width} × ${currentLoad.dimensions.height}`
                : ''}
            </span>
          </div>
          <div className="preview-controls">
            <button className="preview-nav" onClick={previous} disabled={!previous} aria-label="Previous image">‹</button>
            <button className="preview-nav" onClick={next} disabled={!next} aria-label="Next image">›</button>
            <button className="close-button" onClick={onClose} aria-label="Close preview">×</button>
          </div>
        </header>
        <div className="preview-image-area">
          {currentLoad?.imageUrl
            ? <img
                src={currentLoad.imageUrl}
                alt={entry.name}
                onLoad={(event) => {
                  const dimensions = {
                    width: event.currentTarget.naturalWidth,
                    height: event.currentTarget.naturalHeight,
                  }
                  setLoadState((current) => current?.path === entry.path
                    ? { ...current, dimensions }
                    : current)
                }}
              />
            : currentLoad?.failed
              ? <div className="preview-failure"><FileIcon entry={entry} large /><span>Preview unavailable</span></div>
              : <div className="preview-loading"><span className="spinner" /> Loading image…</div>}
        </div>
      </section>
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
