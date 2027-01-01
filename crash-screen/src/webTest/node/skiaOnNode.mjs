// What Skiko, Compose's Skia, needs of a browser to load on Node.js: a `window`, and an XMLHttpRequest that reads its
// .wasm file.
import { readFile } from 'node:fs/promises';

globalThis.window ??= {};
globalThis.XMLHttpRequest ??= class {
    open(method, url) {
        this.url = new URL(url);
    }

    send() {
        readFile(this.url).then(
            (bytes) => {
                this.status = 200;
                this.response = bytes;
                this.onload();
            },
            (error) => this.onerror(error),
        );
    }
};
