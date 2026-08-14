import { readFile } from "node:fs/promises";

const root = new URL("..", import.meta.url);
const read = (path) => readFile(new URL(path, root), "utf8");
const expected = (await read("internal/version/VERSION")).trim();
const packageJson = JSON.parse(await read("web/package.json"));
const lock = JSON.parse(await read("web/package-lock.json"));
const cargo = await read("clients/android/rust/Cargo.toml");
const cargoLock = await read("clients/android/rust/Cargo.lock");
const errors = [];
if (packageJson.version !== expected) errors.push(`web/package.json=${packageJson.version}`);
if (lock.version !== expected || lock.packages?.[""].version !== expected) errors.push("web/package-lock.json root version mismatch");
const cargoVersion = cargo.match(/name\s*=\s*"lumos-core"[\s\S]*?version\s*=\s*"([^"]+)"/u)?.[1];
if (cargoVersion !== expected) errors.push(`Cargo.toml=${cargoVersion ?? "missing"}`);
const cargoLockVersion = cargoLock.match(/\[\[package\]\]\s*name\s*=\s*"lumos-core"\s*version\s*=\s*"([^"]+)"/u)?.[1];
if (cargoLockVersion !== expected) errors.push(`Cargo.lock=${cargoLockVersion ?? "missing"}`);
if (errors.length) throw new Error(`version mismatch: expected ${expected}; ${errors.join(", ")}`);
console.log(`LumosReader ${expected}`);
