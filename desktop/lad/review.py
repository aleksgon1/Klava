"""Transient choice of earlier or later values, only within one verified draft."""
from PySide6.QtCore import QPoint, Qt, QTimer
from PySide6.QtWidgets import QApplication, QFrame, QVBoxLayout

from .repairs import render
from .ui import button, label, row


class RepairReview(QFrame):
    """Keep the insertion caret in the original app while the user clicks a value."""

    def __init__(self):
        super().__init__(None, Qt.Tool | Qt.FramelessWindowHint |
                         Qt.WindowStaysOnTopHint | Qt.WindowDoesNotAcceptFocus)
        self.setAttribute(Qt.WA_ShowWithoutActivating)
        self.setObjectName("bubble")
        self.setWindowTitle("Оговорки")
        self.setStyleSheet("""
            QFrame#bubble { background: #192231; border: 1px solid #48586b; border-radius: 14px; }
            QLabel { color: #e5ebf5; font-size: 13px; }
            QPushButton { color: #e5ebf5; border-radius: 8px; padding: 6px 8px; }
            QPushButton:hover { background: #354157; }
            QPushButton:checked { background: #61ebc6; color: #10231f; }
        """)
        self.timeout = QTimer(self, singleShot=True, interval=30000)
        self.timeout.timeout.connect(self.dismiss)
        self.layout_box = QVBoxLayout(self)
        self.layout_box.setContentsMargins(12, 8, 12, 10)
        self.layout_box.setSpacing(4)
        top = row(spacing=4)
        self.title = label("Оговорки")
        top.addWidget(self.title, 1)
        self.next_pair = self._control("Ещё", self.browse)
        self.original = self._control("Как сказано", self.verbatim)
        self.close_button = button("close", "Оставить выбранное и закрыть")
        self.close_button.setFocusPolicy(Qt.NoFocus)
        self.close_button.clicked.connect(self.dismiss)
        for item in (self.next_pair, self.original, self.close_button):
            top.addWidget(item)
        self.layout_box.addLayout(top)
        self.rows = []
        for i in range(2):
            line = row(spacing=4)
            before = self._control("", lambda _, slot=i: self.select(slot, True))
            after = self._control("", lambda _, slot=i: self.select(slot, False))
            arrow = label("→")
            for item in (before, arrow, after):
                line.addWidget(item, int(item is not arrow))
            self.layout_box.addLayout(line)
            self.rows.append((before, arrow, after))
        self.clear_state()

    def _control(self, name, action):
        from PySide6.QtWidgets import QPushButton
        control = QPushButton(name)
        control.setFocusPolicy(Qt.NoFocus)
        control.setCursor(Qt.PointingHandCursor)
        control.clicked.connect(action)
        return control

    def clear_state(self):
        self.source = ""
        self.changes = []
        self.reverted = set()
        self.page = 0
        self.raw = False
        self.writer = self.target = self.valid = None

    def dismiss(self):
        self.timeout.stop()
        self.hide()
        self.clear_state()
        for before, _, after in self.rows:
            for item in (before, after):
                item.setText("")
                item.setToolTip("")
                item.setAccessibleName("")

    def present(self, source, changes, target, anchor, valid, writer):
        self.dismiss()
        self.source, self.changes = source, changes
        self.target, self.anchor = target, anchor
        self.valid, self.writer = valid, writer
        self.refresh()
        self.show()

    def refresh(self):
        n = len(self.changes)
        self.title.setText(f"Оговорки · {n}" if n <= 2 else f"{self.page + 1}–{min(self.page + 2, n)} из {n}")
        self.next_pair.setVisible(n > 2)
        self.original.setText("Исправить" if self.raw else "Как сказано")
        area = (QApplication.screenAt(self.anchor) or QApplication.primaryScreen()).availableGeometry()
        width = min(414, area.width())
        for i, (left, arrow, right) in enumerate(self.rows, self.page):
            visible = i < n
            for item in (left, arrow, right):
                item.setVisible(visible)
            if not visible:
                continue
            change = self.changes[i]
            for control, text, first in ((left, change.before, True), (right, change.after, False)):
                control.setCheckable(True)
                control.setChecked(not self.raw and (i in self.reverted) == first)
                control.setText(control.fontMetrics().elidedText(text, Qt.ElideRight, width // 2 - 52))
                control.setToolTip(text)
                control.setAccessibleName(("Вернуть " if first else "Исправить на ") + text)
        self.setFixedWidth(width)
        self.layout_box.activate()
        self.setFixedHeight(self.layout_box.sizeHint().height())
        x = min(self.anchor.x(), area.right() + 1 - width)
        y = self.anchor.y() + 12
        if y + self.height() > area.bottom():
            y = self.anchor.y() - self.height() - 32
        self.move(QPoint(max(area.left(), x), max(area.top(), y)))
        self.timeout.start()

    def browse(self):
        self.page = self.page + 2 if self.page + 2 < len(self.changes) else 0
        self.refresh()

    def select(self, offset, earlier):
        i = self.page + offset
        if not 0 <= i < len(self.changes):
            return
        (self.reverted.add if earlier else self.reverted.discard)(i)
        self.raw = False
        self.apply()

    def verbatim(self):
        self.raw = not self.raw
        self.apply()

    def apply(self):
        text = self.source if self.raw else render(self.source, self.changes, self.reverted)
        try:
            if not self.valid or not self.valid():
                self.dismiss()
                return
            self.writer(text)
        except (RuntimeError, ValueError, OSError):
            self.dismiss()
            return
        self.refresh()
