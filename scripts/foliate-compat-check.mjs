import { withoutUnsafeSandboxPair } from "../web/build/foliateCompatibility.ts";

const input = `a.setAttribute("sandbox", "allow-scripts allow-same-origin"); b.sandbox = "allow-same-origin allow-scripts";`;
const output = withoutUnsafeSandboxPair(input);
if (/allow-scripts\s+allow-same-origin|allow-same-origin\s+allow-scripts/.test(output)) {
  throw new Error(`unsafe sandbox pair remains: ${output}`);
}
if (!output.includes("allow-same-origin")) throw new Error("same-origin inspection capability was removed");
console.log(output);
