"""Offline controls for the fiveMinutes release check; no device or run archive."""
from contextlib import redirect_stdout
from io import StringIO
import json
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest

if __package__:
    from . import verify_conversation_facts as checker
else:
    import verify_conversation_facts as checker


# Independent examples, not strings generated from the recognizer patterns.
# Each replacement changes one instruction while preserving its context.
CONTROLS = (
    ('1D', 'поверните налево у синего дверного проема', 'налево', 'направо'),
    ('1Q', 'соберите 17 печатных карт', '17', '71'),
    ('1N', 'не используйте лифт', 'не ', ''),
    ('2D', 'поднимитесь наверх из заднего дворика', 'заднего', 'переднего'),
    ('2Q', 'группа уходит в 8:45', '8:45', '8:54'),
    ('2N', 'западные ворота не открыты', 'не ', ''),
    ('3D', 'оставайтесь на правой стороне', 'правой', 'левой'),
    ('3Q', 'лимит на количество людей на мосту — 26 человек', '26', '62'),
    ('3N', 'не собирайтесь в центре моста', 'в центре', 'в конце'),
    ('4D', 'двигайтесь на восток вдоль канала', 'восток', 'запад'),
    ('4Q', 'возьмите 14 ключей', 'возьмите', 'выбросьте'),
    ('4N', 'не раздавайте запасной ключ', 'запасной', 'основной'),
    ('5D', 'поверните направо у зеленого киоска', 'направо', 'налево'),
    ('5Q', 'рабочий участок под номером 32', '32', '320'),
    ('5N', 'не входите в зону погрузки', 'не ', ''),
    ('6D', 'пройдите на юг вдоль забора', 'юг', 'север'),
    ('6Q', '240 метров', 'метров', 'километров'),
    ('6N', 'короткий путь через траву закрыт', 'закрыт', 'открыт'),
    ('7D', 'спуститесь в нижний зал', 'нижний', 'верхний'),
    ('7Q', 'демонстрация начнется в 13:15', '13:15', '13:50'),
    ('7N', 'не бронируйте переднюю скамью для своей команды', 'переднюю', 'заднюю'),
    ('8D', 'воспользуйтесь северным входом', 'северным', 'южным'),
    ('8Q', 'оставьте одиннадцать бутылок', 'оставьте', 'выбросьте'),
    ('8N', 'не наполняйте снова стеклянные бутылки', 'стеклянные', 'стаканные'),
    ('9D', 'пройдите по узкому пути слева от пруда', 'слева', 'справа'),
    ('9Q', 'ищите 38 билетов', '38', '83'),
    ('9N', 'не учитывайте желтые билеты', 'не ', ''),
    ('10D', 'уходите через восточную дверь', 'восточную', 'западную'),
    ('10Q', 'подождите 40 секунд', 'секунд', 'минут'),
    ('10N', 'не закрывайте защелку', 'не ', ''),
)
LEFT = 'оставляя сад и старую каменную стену слева от себя'
RU = '. '.join(row[1] for row in CONTROLS).replace('240 метров', '240 метров, ' + LEFT) + '.'
SOURCE = Path(__file__).resolve().parents[2] / 'test-data/corpus/listening-latency/en.txt'
EN = ' '.join(line for line in SOURCE.read_text(encoding='utf-8').splitlines() if not line.startswith('#'))


def evidence(translation):
    row = dict(event='row', status='COMPLETE', original=EN, translation=translation)
    blocks = [dict(event='screen-block', field='on-en300-' + field, ordinal=0,
                   start=0, end=len(text), text=text) for field, text in [('original', EN), ('translation', translation)]]
    return [row, *blocks, dict(event='case-complete')]


def write_events(path, events):
    path.write_text(''.join(json.dumps(dict(e, id='on-en300')) + '\n' for e in events), encoding='utf-8')


class FactChecks(unittest.TestCase):
    def test_each_distortion_omission_and_duplicate_loses_its_own_point(self):
        self.assertEqual(30, len(CONTROLS))
        self.assertEqual([], list(checker.failures(RU, 1)))
        for key, phrase, before, after in CONTROLS:
            for replacement in (phrase.replace(before, after), '', phrase + '. ' + phrase):
                with self.subTest(key=key, replacement=replacement):
                    self.assertEqual([key], list(checker.failures(RU.replace(phrase, replacement), 1)))

    def test_distance_must_not_be_the_tail_of_a_larger_number(self):
        source = ' '.join(EN.lower().split())
        for side, text, distance, unit in ((0, source, 'two hundred and forty', 'meters'),
                                           (1, RU, '240', 'метров')):
            numeric = text.replace(distance + ' ' + unit, '240 ' + unit)
            self.assertEqual([], list(checker.failures(numeric, side)))
            for number in ('1 240', '1,240', '1.240', '1\u202f240'):
                with self.subTest(side=side, number=number):
                    changed = numeric.replace('240 ' + unit, number + ' ' + unit)
                    self.assertEqual(['6Q'], list(checker.failures(changed, side)))

    def test_order(self):
        first, second = CONTROLS[20][1], CONTROLS[23][1]
        moved = RU.replace(first, '').replace(second, second + '. ' + first)
        self.assertEqual(['7N'], list(checker.failures(moved, 1)))
        moved = RU.replace(second, '').replace(first, second + '. ' + first)
        self.assertEqual(['8N'], list(checker.failures(moved, 1)))
        self.assertIsNotNone(checker.check_left(RU.replace(LEFT, '') + ' ' + LEFT + '.', 1))

    def test_action_quantity_and_negation_are_not_interchangeable(self):
        for key, before, after in (
            ('1Q', 'соберите', 'раздайте'), ('4Q', '14 ключей', '41 ключей'),
            ('8Q', 'одиннадцать', 'двенадцать'), ('9Q', 'ищите', 'выбросьте'),
            ('6D', 'пройдите на юг', 'не пройдите на юг'), ('1N', 'не используйте', 'не не используйте'),
        ):
            with self.subTest(key=key):
                self.assertEqual([key], list(checker.failures(RU.replace(before, after), 1)))

    def test_bench_and_refill(self):
        for index, accepted, rejected in (
            (20, ('не резервируйте первую скамью', 'не занимайте переднюю скамейку',
                  'не бронируйте первую скамейку для своей команды'),
             ('резервируйте первую скамью', 'не стоит брать для своей команды места у входа',
              'не отводите переднюю ложу', 'не занимайте скамью', 'не красьте первую скамью',
              'не резервируйте первую скамью для другой команды')),
            (23, ('не заполняйте заново стеклянные бутылки', 'не наполняйте стеклянные бутылки повторно',
                  'не наливайте повторно воду в стеклянные бутылки', 'не заполняйте снова стеклянные бутылки'),
             ('не заполняйте стеклянные бутылки', 'не наполняйте снова бутылки',
              'наполняйте повторно стеклянные бутылки', 'не опустошайте повторно стеклянные бутылки',
              'не наполняйте снова стеклянные банки', 'не наполняйте снова пластиковые бутылки')),
        ):
            key, phrase = CONTROLS[index][:2]
            for variant in accepted + rejected:
                with self.subTest(variant=variant):
                    self.assertEqual([] if variant in accepted else [key],
                                     list(checker.failures(RU.replace(phrase, variant), 1)))

    def test_landmarks_on_walkers_left(self):
        self.assertIsNone(checker.check_left(EN, 0))
        for source in (EN.replace('on your left', 'on your right'), EN.replace('the garden and ', ''),
                       EN.replace('keeping', 'not keeping')):
            self.assertIsNotNone(checker.check_left(source, 0))
        for variant in (LEFT, 'оставьте слева от себя сад и старую каменную стену',
                        'сад и старая каменная стена остаются слева от вас',
                        'слева от вас будут сад и старая каменная стена'):
            with self.subTest(variant=variant):
                self.assertIsNone(checker.check_left(RU.replace(LEFT, variant), 1))

    def test_relation_is_independent_of_thirty_points(self):
        for variant in ('', 'оставайтесь слева от сада и старой каменной стены', 'не ' + LEFT,
                        LEFT.replace('слева', 'справа'), LEFT.replace('себя', 'дороги'),
                        LEFT.replace('сад и ', ''), LEFT.replace(' и старую каменную стену', ''),
                        LEFT.replace('старую ', ''), LEFT.replace('каменную ', ''),
                        LEFT + '. ' + LEFT, LEFT + ', а стену справа', 'пройдите мимо сада и стены'):
            with self.subTest(variant=variant):
                text = RU.replace(LEFT, variant)
                self.assertEqual([], list(checker.failures(text, 1)))
                self.assertIsNotNone(checker.check_left(text, 1))

    def test_full_score_does_not_override_reversed_relation(self):
        with TemporaryDirectory() as tmp:
            path = Path(tmp) / 'events.jsonl'
            for relation, code in ((LEFT, 0), ('оставайтесь слева от сада и старой каменной стены', 1)):
                write_events(path, evidence(RU.replace(LEFT, relation)))
                with redirect_stdout(StringIO()) as output:
                    result = checker.grade(path, True)
                self.assertEqual(code, result, output.getvalue())
                self.assertIn('original: 30/30 PASS', output.getvalue())
                self.assertIn('translation: 30/30 PASS', output.getvalue())
                self.assertIn('translation 6-left: ' + ('REVIEW' if code else 'PASS'), output.getvalue())

    def test_incomplete_evidence_never_prints_a_score(self):
        row, *blocks, complete = evidence(RU)
        with TemporaryDirectory() as tmp:
            path = Path(tmp) / 'events.jsonl'
            for events in ([row, *blocks], [row, blocks[0], complete], [row, row, *blocks, complete],
                           [row, blocks[0], dict(blocks[1], start=1), complete],
                           [dict(row, translation='different'), *blocks, complete]):
                write_events(path, events)
                with redirect_stdout(StringIO()) as output, self.assertRaises(ValueError):
                    checker.grade(path, False)
                self.assertEqual('', output.getvalue())


if __name__ == '__main__':
    unittest.main()
