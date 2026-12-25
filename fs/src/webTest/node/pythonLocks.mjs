// One Python process that takes and frees OS locks for NodeLocksTest, as `globalThis.kernPythonLocks`. Node awaits this
// module before it loads the tests, so no test waits for Python to start, which takes seconds on a busy machine.
import { spawn } from 'node:child_process';
import { existsSync, mkdtempSync, readFileSync, renameSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { isMainThread } from 'node:worker_threads';

const START_MILLIS = 60000;
const ANSWER_MILLIS = 10000;

// What Windows' python3 exits with where it only names the store to get Python from.
const STORE_STUB = 9009;

// The lock is lockf's, or on Windows, whose Python has no fcntl, msvcrt.locking's of the first byte: a byte range lock
// that overlaps kern's lock of the whole file, which Windows refuses either way round. Its input ends when this process
// does, however that ends, and it then removes its folder and ends too.
const SCRIPT = `
import os, shutil, sys, threading, time
folder = sys.argv[1]
ended = threading.Event()
threading.Thread(target=lambda: (sys.stdin.read(), ended.set()), daemon=True).start()

def lock(file):
    if os.name == 'nt':
        import msvcrt
        msvcrt.locking(file.fileno(), msvcrt.LK_NBLCK, 1)
    else:
        import fcntl
        fcntl.lockf(file, fcntl.LOCK_EX | fcntl.LOCK_NB)

def answer(asked):
    global held
    if held:
        held.close()
        held = None
    if not asked:
        return 'freed'
    file = open(asked, 'r+')
    try:
        lock(file)
    except OSError:
        file.close()
        return 'busy'
    held = file
    return 'taken'

def read(path):
    with open(path, encoding='utf-8') as file:
        return file.read()

def write(path, text):
    with open(path, 'w', encoding='utf-8') as file:
        file.write(text)

# Windows refuses a file for the moment another process, such as a virus scanner, has it open.
def patiently(call, *args):
    for _ in range(200):
        try:
            return call(*args)
        except PermissionError:
            time.sleep(0.005)
    return call(*args)

def serve():
    at = 0
    while not ended.is_set():
        ask = os.path.join(folder, 'ask%d' % at)
        if not os.path.exists(ask):
            time.sleep(0.005)
            continue
        asked = patiently(read, ask)
        try:
            told = answer(asked)
        except Exception as e:
            told = 'failed: %r' % e
        reply = os.path.join(folder, 'answer%d' % at)
        patiently(write, reply + '.new', told)
        patiently(os.replace, reply + '.new', reply)
        at += 1

held = None
print('ready', flush=True)
try:
    serve()
except Exception as e:
    write(os.path.join(folder, 'died'), repr(e))
    ended.wait()
shutil.rmtree(folder, ignore_errors=True)
os._exit(0)
`;

/** What the process says once it is ready, or how it ended before that. */
function started(python) {
    return new Promise((resolve) => {
        let errors = '';
        python.stderr.on('data', (text) => { errors += text; });
        python.stdout.once('data', () => resolve({ ready: true }));
        python.once('error', (error) => resolve({ missing: error.code === 'ENOENT', failure: String(error) }));
        python.once('close', (code) => {
            resolve({ missing: code === STORE_STUB, failure: `ended with ${code}: ${errors}` });
        });
        setTimeout(() => resolve({ failure: `not ready after ${START_MILLIS} ms` }), START_MILLIS).unref();
    });
}

async function startPython() {
    const folder = mkdtempSync(join(tmpdir(), 'kern-fs-python-'));
    const python = spawn('python3', ['-c', SCRIPT, folder], { stdio: 'pipe' });
    python.stdin.on('error', () => {});
    const start = await started(python);
    if (!start.ready) {
        python.stdin.destroy();
        python.kill('SIGKILL');
        rmSync(folder, { recursive: true, force: true });
        const fail = () => { throw new Error(`python3 ${start.failure}`); };
        return { isMissing: start.missing === true, pid: 0, take: fail, free: () => {} };
    }
    for (const kept of [python, python.stdin, python.stdout, python.stderr]) kept.unref();

    // Through files, since a test blocks the event loop that a pipe needs.
    const died = join(folder, 'died');
    let at = 0;
    const ask = (text) => {
        const [asked, answered] = [join(folder, `ask${at}`), join(folder, `answer${at}`)];
        at++;
        writeFileSync(`${asked}.new`, text);
        renameSync(`${asked}.new`, asked);
        const end = Date.now() + ANSWER_MILLIS;
        while (!existsSync(answered)) {
            if (existsSync(died)) throw new Error(`python3 died: ${readFileSync(died, 'utf8')}`);
            if (Date.now() > end) throw new Error('python3 gave no answer');
            Atomics.wait(new Int32Array(new SharedArrayBuffer(4)), 0, 0, 5);
        }
        const told = readFileSync(answered, 'utf8');
        if (told.startsWith('failed')) throw new Error(`python3 ${told}`);
        return told;
    };
    return { isMissing: false, pid: python.pid, take: ask, free: () => { ask(''); } };
}

// Kotlin starts Node once before each run only to list the tests, told so by this argument for Wasm and this module for
// Mocha. Missing that costs one more start of Python.
const listsOnly = process.argv.some((it) => it === '--dryRun' || it.endsWith('kotlin-test-nodejs-empty-runner.js'));

if (isMainThread && !listsOnly) globalThis.kernPythonLocks = await startPython();
