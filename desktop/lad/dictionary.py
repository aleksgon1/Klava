"""User-visible, per-installation personal dictionary controls for Windows."""
from pathlib import Path

from PySide6.QtCore import QEvent, QIODevice, QObject, QSaveFile, Qt
from PySide6.QtGui import QTextCursor
from PySide6.QtWidgets import (QCheckBox, QDialog, QFileDialog, QLineEdit, QListWidget,
                               QListWidgetItem, QPushButton, QVBoxLayout)

from .ui import label, row
from .word_file import MAX_BYTES, decode_words, encode_words


class EditorLearning(QObject):
    """Observe explicit typing in our editor, never other windows or programmatic edits."""

    def __init__(self, editor, personal, allowed):
        super().__init__(editor)
        self.editor, self.personal, self.allowed = editor, personal, allowed
        self.pending = None
        editor.installEventFilter(self)

    def eventFilter(self, obj, event):
        if event.type() == QEvent.FocusOut:
            self.pending = None
        if event.type() != QEvent.KeyPress:
            return False
        if (not self.personal.enabled or not self.allowed() or
                event.modifiers() & (Qt.ControlModifier | Qt.AltModifier | Qt.MetaModifier)):
            self.pending = None
            return False
        c = self.editor.textCursor()
        erasing = event.key() in (Qt.Key_Backspace, Qt.Key_Delete)
        typed = event.text()
        if erasing or c.hasSelection():
            if not c.hasSelection():
                if event.key() == Qt.Key_Backspace:
                    c.movePosition(QTextCursor.Left)
                c.select(QTextCursor.WordUnderCursor)
            word = c.selectedText()
            if (self.personal.training and 2 <= len(word) <= 24 and word.isalpha()
                    and (not self.pending or self.pending[0] != c.selectionStart())):
                self.pending = c.selectionStart(), word
        elif typed and (typed.isspace() or typed in ".,!?;:"):
            self.boundary()
        elif not typed.isalpha():
            self.pending = None
        return False

    def boundary(self, virtual=False):
        """Only edit the current local word, never select text in other programs."""
        pending, self.pending = self.pending, None
        c = self.editor.textCursor()
        if c.hasSelection() or not self.personal.enabled:
            return
        end = c.position()
        if not c.movePosition(QTextCursor.Left):
            return
        c.select(QTextCursor.WordUnderCursor)
        word = c.selectedText()
        if (not word.isalpha() or len(word) > 26 or c.selectionEnd() != end
                or (c.selectionStart() and not str(c.document().characterAt(c.selectionStart()-1)).isspace())
                or (end < c.document().characterCount()-1 and not str(c.document().characterAt(end)).isspace())):
            return
        if pending and pending[0] == c.selectionStart():
            self.personal.observe(pending[1], word)
        else:
            fixed = self.personal.apply(word)
            if fixed != word:
                c.insertText(fixed)
                self.editor.setTextCursor(c)
                word = fixed
        if not virtual:
            self.personal.learn(word)


class WordTransferDialog(QDialog):
    """A read-only preview until the user accepts the checked spellings."""
    def __init__(self, parent, words, importing):
        super().__init__(parent)
        self.setObjectName("home")
        self.setWindowTitle("Импорт слов" if importing else "Экспорт слов")
        self.resize(505, 435)
        self.previous = {}
        box = QVBoxLayout(self)
        box.setContentsMargins(16, 16, 16, 16)
        info = label("Выберите записи. Замены требуют подтверждения." if importing else
                     "В открытом файле TXT будут только выбранные ручные записи. "
                     "История ввода, замены и частоты останутся на компьютере.", "hint")
        info.setWordWrap(True)
        box.addWidget(info)
        self.items = QListWidget()
        self.items.setAccessibleName("Выбор слов для переноса")
        same = 0
        for word in words:
            key = word.lower()
            old = self.previous[key] = parent.data.rules.get(key)
            caption = word
            if importing and old == (word, 2) and key in parent.data.manual:
                same += 1
                continue
            if importing:
                if old is None:
                    caption += "   ·   Новое слово"
                elif old[0] == word:
                    caption += "   ·   Сохранить вручную"
                elif old[0].lower() == key:
                    caption += "   ·   Заменит «" + old[0] + "»"
                else:
                    caption += "   ·   Заменит правило «" + key + " → " + old[0] + "»"
            item = QListWidgetItem(caption)
            item.setToolTip(caption)
            item.setData(Qt.UserRole, word)
            item.setFlags(item.flags() | Qt.ItemIsUserCheckable)
            item.setCheckState(Qt.Unchecked if importing and old else Qt.Checked)
            self.items.addItem(item)
        self.items.setWordWrap(True)
        box.addWidget(self.items, 1)
        if same:
            box.addWidget(label(f"Уже в словаре — {same}. Эти слова останутся без изменений.", "hint"))
        self.confirm = QPushButton("Импортировать" if importing else "Сохранить в файл")
        self.confirm.setObjectName("confirm")
        self.confirm.clicked.connect(self.accept)
        self.confirm.setAutoDefault(False)
        cancel = QPushButton("Отмена")
        cancel.clicked.connect(self.reject)
        cancel.setDefault(True)
        line = row()
        self.summary = label("")
        line.addWidget(self.summary, 1)
        line.addWidget(cancel)
        line.addWidget(self.confirm)
        box.addLayout(line)
        self.items.itemChanged.connect(self.update_count)
        self.update_count()

    def selected(self):
        return [self.items.item(i).data(Qt.UserRole) for i in range(self.items.count())
                if self.items.item(i).checkState() == Qt.Checked]

    def update_count(self):
        size = len(self.selected())
        self.summary.setText(f"Выбрано — {size}")
        self.confirm.setEnabled(bool(size))


class DictionaryDialog(QDialog):
    def __init__(self, personal, parent):
        super().__init__(parent)
        self.data = personal
        self.setWindowTitle("Личный словарь · Клавдия")
        self.setObjectName("home")
        self.setStyleSheet("""
            QDialog { background: #101620; color: #f4f7ff; }
            QCheckBox { spacing: 8px; }
            QLineEdit, QListWidget { border-radius: 8px; background: #192231;
                color: #f4f7ff; border: 1px solid #3a495e; padding: 7px; }
            QListWidget::item { padding: 3px 6px; }
            QListWidget::item:selected { background: #285855; }
            QPushButton#confirm { background: #61ebc6; color: #10231f; padding: 8px 14px; }
        """)
        self.resize(570, 568)
        box = QVBoxLayout(self)
        box.setSpacing(10)
        box.setContentsMargins(20, 20, 20, 18)
        box.addWidget(label("Личный словарь", "name"))
        self.enabled = QCheckBox("Использовать личный словарь")
        self.enabled.setChecked(personal.enabled)
        self.learning = QCheckBox("Учиться на исправлениях и нажатиях")
        self.learning.setChecked(personal.learning)
        self.learning.setEnabled(personal.enabled)
        self.enabled.toggled.connect(self.configure)
        self.learning.toggled.connect(self.configure)
        box.addWidget(self.enabled)
        box.addWidget(self.learning)
        intro = label("После двух одинаковых исправлений Клавдия запомнит замену. "
                      "Между Android и Windows можно переносить вручную добавленные слова.", "hint")
        intro.setWordWrap(True)
        box.addWidget(intro)
        entry = row()
        self.source, self.target = QLineEdit(), QLineEdit()
        for field, title in ((self.source, "Как слышится"), (self.target, "Как писать")):
            field.setPlaceholderText(title)
            field.setAccessibleName(title)
            field.setMaxLength(68)
            entry.addWidget(field, 1)
        self.add_button = QPushButton("Добавить")
        self.add_button.setObjectName("confirm")
        self.add_button.clicked.connect(self.add)
        self.add_button.setDefault(True)
        entry.addWidget(self.add_button)
        box.addLayout(entry)
        self.status = label("Например, «гит хаб» → «GitHub». Для нового слова заполните правое поле.", "hint")
        self.status.setWordWrap(True)
        box.addWidget(self.status)
        self.search = QLineEdit()
        self.search.setPlaceholderText("Найти слово или замену")
        self.search.setAccessibleName("Найти слово или замену")
        self.search.textChanged.connect(self.refresh)
        box.addWidget(self.search)
        self.items = QListWidget()
        self.items.setAccessibleName("Слова и замены")
        self.items.currentItemChanged.connect(self.selection)
        self.items.itemDoubleClicked.connect(self.copy_item)
        box.addWidget(self.items, 1)
        transfer = row()
        self.export_button = QPushButton("Экспорт слов…")
        self.import_button = QPushButton("Импорт слов…")
        self.export_button.clicked.connect(self.export_words)
        self.import_button.clicked.connect(self.import_words)
        for button in self.export_button, self.import_button:
            button.setAutoDefault(False)
            transfer.addWidget(button)
        box.addLayout(transfer)
        footer = row()
        self.clear = QPushButton("Очистить всё")
        self.clear.clicked.connect(self.erase)
        self.remove = QPushButton("Удалить")
        self.remove.clicked.connect(self.forget)
        done = QPushButton("Готово")
        done.clicked.connect(self.accept)
        for btn in self.remove, self.clear, done:
            btn.setAutoDefault(False)
            footer.addWidget(btn)
        box.addLayout(footer)
        self.refresh()

    def export_words(self):
        words = self.data.exportable()
        if not words:
            self.status.setText("Добавьте отдельное слово в правом поле. Для старой записи "
                                "дважды нажмите на неё и сохраните слово заново.")
            return
        preview = WordTransferDialog(self, words, False)
        try:
            if not preview.exec():
                return
            chosen = preview.selected()
            dest, _ = QFileDialog.getSaveFileName(self, "Сохранить словарь",
                                                  "Klavdia-words.txt", "Словарь Клавдии (*.txt)")
            if not dest:
                return
            out = QSaveFile(dest)
            data = encode_words(chosen)
            if (not out.open(QIODevice.WriteOnly) or out.write(data) != len(data)
                    or not out.commit()):
                self.status.setText("Не удалось сохранить файл. Проверьте выбранную папку.")
                return
            self.status.setText(f"Сохранено слов — {len(chosen)}. Перенесите файл на второе устройство.")
        finally:
            preview.deleteLater()

    def import_words(self):
        source, _ = QFileDialog.getOpenFileName(self, "Открыть словарь", "",
                                                "Словарь Клавдии (*.txt);;Все файлы (*)")
        if not source:
            return
        try:
            with Path(source).open("rb") as stream:
                words = decode_words(stream.read(MAX_BYTES + 1))
            preview = WordTransferDialog(self, words, True)
            try:
                if not preview.items.count():
                    self.status.setText("Все слова из файла уже есть в словаре.")
                    return
                if not preview.exec():
                    return
                chosen = preview.selected()
                self.data.import_words(chosen, preview.previous)
            finally:
                preview.deleteLater()
        except (OSError, UnicodeError):
            self.status.setText("Не удалось перенести слова. Проверьте файл и доступ к словарю.")
            return
        except ValueError as exc:
            self.status.setText(str(exc))
            return
        self.search.clear()
        self.refresh()
        self.status.setText(f"Импортировано слов — {len(chosen)}.")

    def configure(self):
        self.learning.setEnabled(self.enabled.isChecked())
        self.data.configure(self.enabled.isChecked(), self.learning.isChecked())

    def add(self):
        try:
            value = self.target.text().strip()
            self.data.add(self.source.text().strip() or value, value)
        except ValueError as exc:
            self.status.setText(str(exc))
            return
        self.source.clear()
        self.target.clear()
        self.search.clear()
        self.status.setText("Сохранено. Дважды нажмите на запись, чтобы изменить её.")
        self.refresh()

    def refresh(self):
        self.clear.setText("Очистить всё")
        self.items.clear()
        query = self.search.text().lower().strip()
        used = set()
        for key, (value, count) in reversed(self.data.rules.items()):
            if count == 2:
                used.add(value.lower())
            caption = value if key == value.lower() else f"{key}  →  {value}"
            if key in self.data.manual:
                caption += "   ·   вручную"
            if count == 1:
                caption += "   ·   1 из 2"
            if query in caption.lower():
                self.item(caption, key, True)
        for key, (value, n) in sorted(self.data.words.items(), key=lambda it: -it[1][1]):
            if query in key and key not in used:
                self.item(f"{value}   ·   {n}", key, False)
        self.remove.setEnabled(False)
        self.clear.setEnabled(bool(self.data.words or self.data.rules or self.data.offsets))
        if not self.items.count() and not query and not self.data.rules:
            item = QListWidgetItem("Здесь появятся сохранённые слова и замены")
            item.setFlags(Qt.NoItemFlags)
            self.items.addItem(item)

    def item(self, caption, key, rule):
        item = QListWidgetItem(caption)
        item.setData(Qt.UserRole, (key, rule))
        self.items.addItem(item)

    def selection(self, item):
        self.clear.setText("Очистить всё")
        self.remove.setEnabled(bool(item and item.data(Qt.UserRole)))

    def copy_item(self, item):
        key, rule = item.data(Qt.UserRole)
        self.source.setText(key)
        self.target.setText((self.data.rules if rule else self.data.words)[key][0])

    def forget(self):
        item = self.items.currentItem()
        if item and item.data(Qt.UserRole):
            self.data.forget(*item.data(Qt.UserRole))
            self.refresh()

    def erase(self):
        if self.clear.text() != "Подтвердить":
            self.clear.setText("Подтвердить")
            self.status.setText("Удалятся все замены, частоты слов и настройки касаний. "
                                "Для отмены выберите любую запись.")
            return
        self.data.clear()
        self.refresh()
        self.status.setText("Словарь и настройки касаний очищены.")
