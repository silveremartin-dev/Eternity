/**
 * Eternity II Web Client
 * JavaScript application for solving visualization
 */

class EternityApp {
    constructor() {
        this.boardSize = 16;
        this.cells = [];
        this.isRunning = false;
        this.startTime = null;
        this.ws = null;
        this.wsPollTimer = null;
        this.serverConnected = false;
        this.stats = {
            placedCount: 0,
            candidatesChecked: 0,
            maxDepth: 0
        };

        this.init();
    }

    init() {
        this.createBoard();
        this.bindEvents();
        this.connectWebSocket();
        this.checkServerStatus();
        this.log('Application initialized');
    }

    createBoard() {
        const board = document.getElementById('board');
        board.innerHTML = '';
        this.cells = [];
        board.style.gridTemplateColumns = `repeat(${this.boardSize}, 1fr)`;

        for (let y = 0; y < this.boardSize; y++) {
            for (let x = 0; x < this.boardSize; x++) {
                const cell = document.createElement('div');
                cell.className = 'cell';
                cell.dataset.x = x;
                cell.dataset.y = y;

                // Mark corners and edges
                const isCorner = (x === 0 || x === this.boardSize - 1) &&
                    (y === 0 || y === this.boardSize - 1);
                const isEdge = x === 0 || x === this.boardSize - 1 ||
                    y === 0 || y === this.boardSize - 1;

                if (isCorner) {
                    cell.classList.add('corner');
                } else if (isEdge) {
                    cell.classList.add('edge-piece');
                }

                board.appendChild(cell);
                this.cells.push(cell);
            }
        }
        this.updateStats();
    }

    bindEvents() {
        // Navigation
        document.querySelectorAll('.nav-btn').forEach(btn => {
            btn.addEventListener('click', (e) => this.switchView(e.target.dataset.view));
        });

        // Controls
        document.getElementById('startBtn').addEventListener('click', () => this.start());
        document.getElementById('pauseBtn').addEventListener('click', () => this.pause());
        document.getElementById('resetBtn').addEventListener('click', () => this.reset());

        // Puzzle selection cards
        document.querySelectorAll('.puzzle-card [data-size]').forEach(btn => {
            btn.addEventListener('click', (e) => {
                const size = parseInt(e.currentTarget.dataset.size, 10);
                if (size > 0 && size <= 32) {
                    this.selectPuzzle(size, e.currentTarget.dataset.name || `${size}x${size}`);
                }
            });
        });
    }

    selectPuzzle(size, name) {
        this.boardSize = size;
        this.reset();
        this.createBoard();
        this.switchView('solver');
        this.log(`Selected puzzle: ${name} (${size}x${size})`);
    }

    switchView(viewName) {
        // Update nav buttons
        document.querySelectorAll('.nav-btn').forEach(btn => {
            btn.classList.toggle('active', btn.dataset.view === viewName);
        });

        // Update views
        document.querySelectorAll('.view').forEach(view => {
            view.classList.toggle('active', view.id === viewName + 'View');
        });
    }

    getServerHost() {
        return (window.location.hostname && window.location.hostname.length > 0)
            ? window.location.hostname
            : 'localhost';
    }

    connectWebSocket() {
        const host = this.getServerHost();
        const wsUrl = `ws://${host}:12346`;
        try {
            const ws = new WebSocket(wsUrl);
            this.ws = ws;
            ws.onopen = () => {
                this.serverConnected = true;
                this.setConnectionStatus(true, 'Connected (WS)');
                this.log(`WebSocket connected to ${wsUrl}`);
                ws.send(JSON.stringify({ command: 'SERVER_STATS' }));
                if (this.wsPollTimer) clearInterval(this.wsPollTimer);
                this.wsPollTimer = setInterval(() => {
                    if (ws.readyState === WebSocket.OPEN) {
                        ws.send(JSON.stringify({ command: 'SERVER_STATS' }));
                    }
                }, 2000);
            };
            ws.onmessage = (event) => {
                try {
                    const data = JSON.parse(event.data);
                    if (data.command === 'SERVER_STATS') {
                        this.applyServerStats(data);
                    }
                } catch (e) {
                    // Ignore malformed payload
                }
            };
            ws.onclose = () => {
                this.serverConnected = false;
                if (this.wsPollTimer) {
                    clearInterval(this.wsPollTimer);
                    this.wsPollTimer = null;
                }
                setTimeout(() => this.connectWebSocket(), 5000);
            };
            ws.onerror = () => {
                // Handled by onclose / HTTP health fallback
            };
        } catch (e) {
            // Fallback to HTTP health check
        }
    }

    applyServerStats(data) {
        if (typeof data.placedCount === 'number' && data.placedCount > 0 && !this.isRunning) {
            this.stats.placedCount = data.placedCount;
            this.stats.maxDepth = Math.max(this.stats.maxDepth, data.placedCount);
        }
        if (typeof data.piecesPerSecond === 'number') {
            document.getElementById('pps').textContent = this.formatNumber(Math.round(data.piecesPerSecond));
        }
        if (typeof data.uptimeMs === 'number') {
            document.getElementById('elapsed').textContent = this.formatTime(data.uptimeMs / 1000);
        }
        if (typeof data.bestScore === 'number' && typeof data.maxScore === 'number' && data.maxScore > 0) {
            const pct = Math.round((data.bestScore / data.maxScore) * 100);
            document.getElementById('progressFill').style.width = `${pct}%`;
            document.getElementById('progressPercent').textContent = `${pct}% (${data.bestScore}/${data.maxScore})`;
        }
    }

    setConnectionStatus(connected, label) {
        const statusDot = document.getElementById('serverStatus');
        const statusText = document.getElementById('serverStatusText');
        statusDot.className = connected ? 'status-dot connected' : 'status-dot error';
        statusText.textContent = label;
    }

    async checkServerStatus() {
        if (this.serverConnected) return;
        const host = this.getServerHost();
        try {
            const response = await fetch(`http://${host}:12348/health`);
            if (response && response.ok) {
                this.setConnectionStatus(true, 'Connected');
                this.log('Connected to server health endpoint');
            } else {
                throw new Error('Server error');
            }
        } catch (error) {
            if (!this.serverConnected) {
                this.setConnectionStatus(false, 'Disconnected (Demo)');
                this.log('Cannot connect to server - running in demo mode');
                setTimeout(() => this.checkServerStatus(), 5000);
            }
        }
    }

    start() {
        if (this.isRunning) return;

        this.isRunning = true;
        this.startTime = Date.now();
        this.log('Solver started');

        // Demo: simulate solving
        this.simulateSolving();
    }

    simulateSolving() {
        if (!this.isRunning) return;

        // Randomly fill a cell
        const emptyCells = this.cells.filter(c => !c.classList.contains('filled'));
        if (emptyCells.length > 0) {
            const randomCell = emptyCells[Math.floor(Math.random() * emptyCells.length)];
            randomCell.classList.add('filled');
            this.stats.placedCount++;
            this.stats.candidatesChecked += Math.floor(Math.random() * 1000) + 100;
            this.stats.maxDepth = Math.max(this.stats.maxDepth, this.stats.placedCount);

            this.updateStats();
        }

        if (this.stats.placedCount < this.boardSize * this.boardSize) {
            setTimeout(() => this.simulateSolving(), 50);
        } else {
            this.isRunning = false;
            this.log('Puzzle solved!');
        }
    }

    pause() {
        this.isRunning = false;
        this.log('Solver paused');
    }

    reset() {
        this.isRunning = false;
        this.startTime = null;
        this.stats = { placedCount: 0, candidatesChecked: 0, maxDepth: 0 };

        this.cells.forEach(cell => {
            cell.classList.remove('filled');
        });

        document.getElementById('progressEta').textContent = 'ETA: --';
        this.updateStats();
        this.log('Board reset');
    }

    updateStats() {
        const total = this.boardSize * this.boardSize;
        const percent = Math.round((this.stats.placedCount / total) * 100);
        const elapsed = this.startTime ? (Date.now() - this.startTime) / 1000 : 0;

        // Placed count
        document.getElementById('placedCount').textContent =
            `${this.stats.placedCount}/${total}`;

        // Pieces per second
        const pps = elapsed > 0 ? Math.round(this.stats.placedCount / elapsed) : 0;
        document.getElementById('pps').textContent = this.formatNumber(pps);

        // Candidates per second
        const cps = elapsed > 0 ? Math.round(this.stats.candidatesChecked / elapsed) : 0;
        document.getElementById('cps').textContent = this.formatNumber(cps);

        // Elapsed time
        document.getElementById('elapsed').textContent = this.formatTime(elapsed);

        // Max depth
        document.getElementById('depth').textContent = this.stats.maxDepth;

        // Progress bar
        document.getElementById('progressFill').style.width = `${percent}%`;
        document.getElementById('progressPercent').textContent = `${percent}%`;

        // ETA
        if (pps > 0 && this.stats.placedCount < total) {
            const remaining = (total - this.stats.placedCount) / pps;
            document.getElementById('progressEta').textContent = `ETA: ${this.formatTime(remaining)}`;
        } else if (this.stats.placedCount >= total) {
            document.getElementById('progressEta').textContent = 'Complete!';
        }

        // Global stats
        document.getElementById('totalCandidates').textContent =
            this.formatNumber(this.stats.candidatesChecked);
        document.getElementById('totalPieces').textContent =
            this.formatNumber(this.stats.placedCount);
        document.getElementById('avgSpeed').textContent =
            (cps / 1000000).toFixed(2);
    }

    formatNumber(n) {
        if (n >= 1000000) return (n / 1000000).toFixed(1) + 'M';
        if (n >= 1000) return (n / 1000).toFixed(1) + 'K';
        return n.toString();
    }

    formatTime(seconds) {
        const mins = Math.floor(seconds / 60);
        const secs = Math.floor(seconds % 60);
        return `${mins.toString().padStart(2, '0')}:${secs.toString().padStart(2, '0')}`;
    }

    log(message) {
        const logEl = document.getElementById('log');
        const time = new Date().toLocaleTimeString();
        const entry = document.createElement('div');
        entry.className = 'log-entry';

        const timeSpan = document.createElement('span');
        timeSpan.className = 'time';
        timeSpan.textContent = `[${time}]`;

        entry.appendChild(timeSpan);
        entry.appendChild(document.createTextNode(' ' + String(message)));
        logEl.appendChild(entry);
        logEl.scrollTop = logEl.scrollHeight;
    }
}

// Initialize app
document.addEventListener('DOMContentLoaded', () => {
    window.app = new EternityApp();
});
