#!/usr/bin/env python3
"""Erzeugt aus der index.html der Web-Version die Oberfläche der Android-App.

Die index.html selbst bleibt unverändert. Findet sich eine der Stellen nicht mehr genau
einmal, bricht der Bau ab, statt eine halb angepasste App zu liefern.
"""
import hashlib
import io
import pathlib
import tarfile
import urllib.request

HERE = pathlib.Path(__file__).resolve().parent
ROOT = HERE.parent.parent
OUT = HERE.parent / "app/src/main/assets"
PDFJS = "6.5.438"
PDFJS_FILES = {
    "pdf.min": "522ad2c83bc8a0010e7f0cc60d0892b77c8d2bf2c9702dc12288311d94270f42",
    "pdf.worker.min": "b4c8353ded0d88d2e2009574a29eb4e0c3ff7e942ecdf51ef5f71566a9667f31",
}

# pdf.js setzt beides voraus. Älteren Android System WebViews fehlt es (vor Version 119 bzw. 114),
# ohne das zweite blieben PDF-Seiten ohne Meldung leer.
POLYFILL = b"""Promise.withResolvers ??= function () {
  let resolve, reject;
  const promise = new this((a, b) => { resolve = a; reject = b; });
  return { promise, resolve, reject };
};
ArrayBuffer.prototype.transferToFixedLength ??= function (length = this.byteLength) {
  const copy = new ArrayBuffer(length);
  new Uint8Array(copy).set(new Uint8Array(this, 0, Math.min(length, this.byteLength)));
  return copy;
};
"""

html = (ROOT / "index.html").read_text(encoding="utf-8")


def swap(old, new, count=1):
    global html
    found = html.count(old)
    if found != count:
        raise SystemExit(f"build_web.py: {found}x statt {count}x gefunden: {old[:70]!r}")
    html = html.replace(old, new)


# PDF-Modul aus der App statt aus dem Internet
swap(f"const PDFJS_VERSION = '{PDFJS}';", "")
start = html.index("const PDFJS_CDN_BASES = [")
end = html.index("];", start) + 2
html = html[:start] + "const PDFJS_CDN_BASES = [new URL('pdfjs/', location.href).href];" + html[end:]
swap("base + 'pdf.min.mjs'", "base + 'pdf.min.js'")
swap("base + 'pdf.worker.min.mjs'", "base + 'pdf.worker.min.js'")
swap("PDF-Modul konnte nicht geladen werden (Internetverbindung nötig)",
     "PDF-Modul konnte nicht geladen werden. Bitte „Android System WebView“ aktualisieren.")

# Speichern über den Android-Dialog; die Meldung kommt erst, wenn die Datei wirklich geschrieben ist
swap("function downloadBlob(blob, filename) {", "function webDownloadBlob(blob, filename) {")
swap("downloadBlob(new Blob(['<?xml version=\"1.0\" encoding=\"UTF-8\"?>\\n', svgBlob], { type: 'image/svg+xml;charset=utf-8' }), name);",
     "if (!await nativeExport(new Blob(['<?xml version=\"1.0\" encoding=\"UTF-8\"?>\\n', svgBlob], { type: 'image/svg+xml' }), name)) { setLoading(false); return; }")
swap("            downloadBlob(blob, name);\n            toast(rasterized",
     "            if (!await nativeExport(blob, name)) { setLoading(false); return; }\n            toast(rasterized")
swap("          downloadBlob(blob, name);\n          toast(`Gespeichert",
     "          if (!await nativeExport(blob, name)) { setLoading(false); return; }\n          toast(`Gespeichert")
swap('<button class="btn btn-primary" id="btnConfirmExport">Herunterladen</button>',
     '<button class="btn btn-secondary" id="btnShareExport">Teilen</button>\n'
     '        <button class="btn btn-primary" id="btnConfirmExport">Speichern</button>')

# Rückfrage, wenn eine Datei von außen kommt und schon eine Zeichnung offen ist
swap('  <div class="modal-overlay" id="modalOpenFile">', '''  <div class="modal-overlay" id="modalIncoming">
    <div class="modal-card">
      <div class="modal-header">
        <div class="modal-title">Datei öffnen</div>
        <button class="modal-close" data-close="modalIncoming">&times;</button>
      </div>
      <div class="modal-body">
        <div id="incomingName" style="font-size:13px; overflow-wrap:anywhere;"></div>
        <button class="btn btn-primary" id="btnIncomingNew" style="height:44px; justify-content:center;">Als neue Zeichnung öffnen</button>
        <div style="font-size:12px; color:var(--text-muted);">Die aktuelle Zeichnung wird dabei geschlossen. Speichere sie vorher, wenn du sie behalten möchtest.</div>
        <button class="btn btn-secondary" id="btnIncomingAdd" style="height:44px; justify-content:center;">In die aktuelle Zeichnung einfügen</button>
      </div>
    </div>
  </div>

  <div class="modal-overlay" id="modalOpenFile">''')

swap("Der Browser gibt das zuletzt Kopierte nicht direkt frei. Drücke <b>Strg + V</b>, auf dem Handy lange ins Feld tippen und „Einfügen“ wählen:",
     "In der Zwischenablage liegt kein Bild und keine Zeichnung. Falls doch: lange ins Feld tippen und „Einfügen“ wählen.")
swap("      // ==================== START ====================",
     (HERE / "app.js").read_text(encoding="utf-8")
     + "\n      // ==================== START ====================")
swap("toast('Letzter Stand wiederhergestellt');\n", "toast('Letzter Stand wiederhergestellt');\n        startNative();\n")

for host in ("jsdelivr", "unpkg"):
    if host in html:
        raise SystemExit(f"build_web.py: Verweis auf {host} ist übrig geblieben")

(OUT / "pdfjs").mkdir(parents=True, exist_ok=True)
(OUT / "index.html").write_text(html, encoding="utf-8")

cache = HERE / ".cache"
cache.mkdir(exist_ok=True)
archive = cache / f"pdfjs-dist-{PDFJS}.tgz"
if not archive.exists():
    url = f"https://registry.npmjs.org/pdfjs-dist/-/pdfjs-dist-{PDFJS}.tgz"
    archive.write_bytes(urllib.request.urlopen(url, timeout=120).read())
with tarfile.open(fileobj=io.BytesIO(archive.read_bytes())) as tar:
    for name, digest in PDFJS_FILES.items():
        data = tar.extractfile(f"package/legacy/build/{name}.mjs").read()
        if hashlib.sha256(data).hexdigest() != digest:
            raise SystemExit(f"build_web.py: Prüfsumme von {name} stimmt nicht")
        # .js, damit jedes Android den richtigen Dateityp meldet
        (OUT / "pdfjs" / f"{name}.js").write_bytes(POLYFILL + data)
    (OUT / "pdfjs/LICENSE").write_bytes(tar.extractfile("package/LICENSE").read())
print("Oberfläche erzeugt:", OUT)
