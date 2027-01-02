import unittest

from lad.layout_switch import alternate, fix_layout


class LayoutTest(unittest.TestCase):
    def test_key_map(self):
        self.assertEqual(alternate("Привет Hello Ёж щука"), "Ghbdtn Руддщ ~; oerf")
        self.assertEqual(alternate(alternate("Бюджет ёлка")), "Бюджет ёлка")

    def test_product_and_mixed(self):
        self.assertEqual(fix_layout("Ghbdtn, скинь ссылку на ПшеРги."), "Привет, скинь ссылку на GitHub.")
        self.assertEqual(fix_layout("руддщ, мир!  (GHBDTN)\n«ghbdtn»"), "hello, мир!  (ПРИВЕТ)\n«привет»")

    def test_no_technical_edits(self):
        text = "https://ghbdtn.ru test@ghbdtn.io /ghbdtn #ghbdtn id_ghbdtn ghbdtn25 Hello мир"
        self.assertEqual(fix_layout(text), text)
