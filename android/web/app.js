      // ==================== ANDROID-APP ====================
      // Gegenstück in Kotlin: Bridge in MainActivity.kt
      const native = window.PicPlainNative;

      // ---------- Speichern & Teilen ----------
      const b64 = (blob) => new Promise((resolve, reject) => {
        const r = new FileReader();
        r.onload = () => resolve(r.result.slice(r.result.indexOf(',') + 1));
        r.onerror = () => reject(r.error);
        r.readAsDataURL(blob);
      });
      // In Stücken übergeben, damit auch große Bilder durchpassen
      async function sendBlob(blob, name) {
        const step = 3 * 256 * 1024;
        if (!native.beginFile(name)) throw new Error('Kein Speicherplatz');
        for (let i = 0; i < blob.size; i += step) {
          if (!native.appendFile(await b64(blob.slice(i, i + step)))) throw new Error('Kein Speicherplatz');
        }
      }

      let shareNext = false, exportDone = null;
      // true = Datei wurde gespeichert, false = abgebrochen, geteilt oder bereits gemeldeter Fehler
      async function nativeExport(blob, name) {
        const share = shareNext;
        shareNext = false;
        const mime = blob.type.split(';')[0] || 'application/octet-stream';
        try {
          await sendBlob(blob, name);
        } catch (err) {
          console.error(err);
          toast('Datei konnte nicht gespeichert werden');
          return false;
        }
        if (share) { native.shareFile(mime); return false; }
        const result = await new Promise(res => { exportDone = res; native.saveFile(mime); });
        if (result === 'error') toast('Datei konnte nicht gespeichert werden');
        return result === 'saved';
      }
      window.picPlainExportDone = (result) => { if (exportDone) exportDone(result); exportDone = null; };
      on('btnShareExport', 'click', () => { shareNext = true; $('btnConfirmExport').click(); });

      // ---------- Zwischenablage ----------
      // Die WebView gibt Bilder in der Zwischenablage nicht frei, deshalb läuft alles über Android
      window.ClipboardItem ??= class {
        constructor(data) { this.data = data; }
        get types() { return Object.keys(this.data); }
        async getType(type) { return this.data[type]; }
      };
      Object.defineProperty(navigator, 'clipboard', { configurable: true, value: {
        async writeText(text) { if (!native.copyText(text)) throw new Error('Text zu groß'); },
        async write(items) {
          if (items[0].types.includes('text/plain')) {
            await this.writeText(await (await items[0].getType('text/plain')).text());
            return;
          }
          const blob = await items[0].getType('image/png');
          await sendBlob(blob, 'Ausschnitt.png');
          native.copyImage();
        },
        async read() {
          const found = JSON.parse(native.readClipboard());
          if (found.image) {
            const blob = await (await fetch('/incoming/' + found.image)).blob();
            return [{ types: [found.type], getType: async () => new Blob([blob], { type: found.type }) }];
          }
          if (found.text) return [{ types: ['text/plain'], getType: async () => new Blob([found.text], { type: 'text/plain' }) }];
          return [];
        }
      } });
      // Ältere WebViews kennen navigator.permissions gar nicht
      const askPermission = navigator.permissions?.query.bind(navigator.permissions);
      Object.defineProperty(navigator, 'permissions', { configurable: true, value: {
        async query(d) {
          if (d.name === 'clipboard-read') return { state: 'granted' };
          if (!askPermission) throw new TypeError('Nicht unterstützt');
          return askPermission(d);
        }
      } });

      // ---------- Dateien aus anderen Apps ----------
      // Erst nach dem Wiederherstellen der letzten Zeichnung annehmen, sonst vermischen sich beide
      let incomingFile = null, blankSnap = null, started = false;
      // Unverändert seit dem letzten Öffnen von außen: dann geht nichts verloren
      const untouched = () => !!blankSnap &&
        (state.history[state.histIdx] === blankSnap || state.history[state.histIdx - 1] === blankSnap);
      function openIncoming(fresh) {
        const file = incomingFile;
        incomingFile = null;
        closeModal($('modalIncoming'));
        if (!file) return;
        if (fresh) {
          if (hasObjects() || state.docChosen) $('tbNew').click();
          blankSnap = state.history[state.histIdx];
        }
        openAnyFile(file);
      }
      on('btnIncomingNew', 'click', () => openIncoming(true));
      on('btnIncomingAdd', 'click', () => openIncoming(false));

      window.picPlainIncoming = async () => {
        if (!started) return;
        const raw = native.takeIncoming();
        if (!raw) return;
        const { id, name, type, error } = JSON.parse(raw);
        if (error) { toast('Datei konnte nicht gelesen werden'); return; }
        try {
          const blob = await (await fetch('/incoming/' + id)).blob();
          incomingFile = new File([blob], name, { type });
        } catch (err) {
          console.error(err);
          toast('Datei konnte nicht gelesen werden');
          return;
        }
        // Offene Fenster gehören zur alten Zeichnung
        closePdfPagePicker();
        for (let i = 0; i < 5 && backTarget(); i++) escape();
        if (!hasObjects() || untouched()) { openIncoming(true); return; }
        $('incomingName').textContent = name;
        openModal($('modalIncoming'));
      };

      // ---------- Zurück-Taste ----------
      function backTarget() {
        return document.querySelector('.modal-overlay.active, #modal-text.open, #modal-rename.open') ||
          openSheetEl || drawingPath() || px.sel || getSelection().length > 0;
      }
      // false = nichts zu schließen, die App geht in den Hintergrund
      window.picPlainBack = () => {
        if (pdfPick.modal.classList.contains('active')) { closePdfPagePicker(); return true; }
        if ($('modal-loading').classList.contains('open')) return true;
        if (!backTarget()) return false;
        escape();
        return true;
      };

      // ---------- Farben der Systemleisten ----------
      function syncBars() {
        const bg = (sel) => getComputedStyle(document.querySelector(sel)).backgroundColor;
        native.setBars(bg('header'), bg('.bottom-bar'), document.documentElement.dataset.theme === 'dark');
      }
      new MutationObserver(syncBars).observe(document.documentElement, { attributes: true, attributeFilter: ['data-theme'] });

      function startNative() {
        started = true;
        syncBars();
        native.ready();
        window.picPlainIncoming();
      }
