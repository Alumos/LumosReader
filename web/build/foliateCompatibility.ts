import type { Plugin } from "vite";

export function withoutBookScripts(html: string) {
  return html.replace(/<script\b[^>]*>[\s\S]*?<\/script\s*>|<script\b[^>]*\/\s*>/gi, "");
}

export function withoutUnsafeSandboxPair(code: string) {
  return code.replace(/allow-scripts\s+allow-same-origin|allow-same-origin\s+allow-scripts/g, "allow-same-origin");
}

// foliate-js uses blob URLs for section iframes. Android WebView can leave a
// sandboxed blob iframe waiting forever; load script-free sections through
// srcdoc only when needed, while keeping the original blob path otherwise.
export function foliateCompatibility(): Plugin {
  return {
    name: "foliate-android-compatibility",
    transform(code, id) {
      const paginator = id.endsWith("/foliate-js/paginator.js");
      const fixedLayout = id.endsWith("/foliate-js/fixed-layout.js");
      if (!paginator && !fixedLayout) return;
      const androidBlob = "src.startsWith('blob:')";
      const sanitizeBookScripts = "html.replace(/<script\\b[^>]*>[\\s\\S]*?<\\/script\\s*>|<script\\b[^>]*\\/\\s*>/gi, '')";
      const patches = paginator ? [
        [".replace(/(?<=[{\\s;])-epub-/gi, '')", ".replace(/([{\\s;])-epub-/gi, '$1')"],
        ["return new Promise(resolve => {\n            this.#iframe.addEventListener('load', () => {\n                const doc = this.document", `const html = ${androidBlob} ? await fetch(src).then(response => response.text()) : null\n        return new Promise((resolve, reject) => {\n            this.#iframe.addEventListener('load', () => { try {\n                const doc = this.document`],
        ["                resolve()\n            }, { once: true })\n            this.#iframe.src = src", "                resolve()\n            } catch (error) { reject(error) }\n            }, { once: true })\n            this.#iframe.addEventListener('error', () => reject(new Error('Failed to load book section')), { once: true })\n            if (html == null) this.#iframe.src = src\n            else {\n                this.#iframe.setAttribute('sandbox', 'allow-same-origin')\n                this.#iframe.srcdoc = html\n            }"],
        [".catch(e => {\n                    console.warn(e)\n                    console.warn(new Error(`Failed to load section ${index}`))\n                    return {}\n                })", ".catch(e => { throw new Error(`Failed to load section ${index}`, { cause: e }) })"],
      ] : [
        // Keep the current spread painted while the next fixed-layout spread
        // loads. Upstream clears the closed shadow root first, which produces
        // a blank frame on every second portrait turn (the turns that cross a
        // two-page spread boundary).
        ["        this.#root.replaceChildren()\n        this.#left = null", "        const previous = Array.from(this.#root.children)\n        this.#left = null"],
        ["            this.#side = 'center'\n            this.#render()", "            this.#side = 'center'\n            for (const element of previous) element.remove()\n            this.#render()"],
        ["                : this.#right.blank ? 'left' : side\n            this.#render()", "                : this.#right.blank ? 'left' : side\n            for (const element of previous) element.remove()\n            this.#render()"],
        ["return new Promise(resolve => {\n            iframe.addEventListener('load', () => {\n                const doc = iframe.contentDocument", `const html = ${androidBlob} ? await fetch(src).then(response => response.text()) : null\n        return new Promise((resolve, reject) => {\n            iframe.addEventListener('load', () => { try {\n                const doc = iframe.contentDocument`],
        ["                    onZoom,\n                })\n            }, { once: true })\n            iframe.src = src", "                    onZoom,\n                })\n            } catch (error) { reject(error) }\n            }, { once: true })\n            iframe.addEventListener('error', () => reject(new Error('Failed to load fixed-layout section')), { once: true })\n            if (html == null) iframe.src = src\n            else {\n                iframe.setAttribute('sandbox', 'allow-same-origin')\n                iframe.srcdoc = html\n            }"],
      ];
      for (const [from, to] of patches) {
        if (!code.includes(from)) throw new Error(`foliate-js compatibility patch is stale: ${id}`);
        code = code.replace(from, to);
      }
      code = code
        .replaceAll("if (html == null) this.#iframe.src = src", "if (html == null || " + sanitizeBookScripts + " === html) this.#iframe.src = src")
        .replaceAll("if (html == null) iframe.src = src", "if (html == null || " + sanitizeBookScripts + " === html) iframe.src = src")
        .replaceAll("iframe.srcdoc = html", "iframe.srcdoc = " + sanitizeBookScripts);
      return withoutUnsafeSandboxPair(code);
    },
  };
}
