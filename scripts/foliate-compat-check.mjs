import { withoutBookScripts, withoutUnsafeSandboxPair } from "../web/build/foliateCompatibility.ts";

const input = `a.setAttribute("sandbox", "allow-scripts allow-same-origin"); b.sandbox = "allow-same-origin allow-scripts";`;
const output = withoutUnsafeSandboxPair(input);
if (/allow-scripts\s+allow-same-origin|allow-same-origin\s+allow-scripts/.test(output)) {
  throw new Error(`unsafe sandbox pair remains: ${output}`);
}
if (!output.includes("allow-same-origin")) throw new Error("same-origin inspection capability was removed");
console.log(output);

const inputHTML = '<html><head><script>alert(1)</script><script src="bad.js" /></head><body><p>正文</p><img src="cover.jpg"></body></html>';
const outputHTML = withoutBookScripts(inputHTML);
if (/<script\b/i.test(outputHTML)) throw new Error(`book scripts remain: ${outputHTML}`);
if (!outputHTML.includes('<p>正文</p>') || !outputHTML.includes('src="cover.jpg"')) throw new Error(`book markup changed: ${outputHTML}`);
console.log(outputHTML);
