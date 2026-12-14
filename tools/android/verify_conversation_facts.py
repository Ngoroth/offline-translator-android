"""Grade the fixed fiveMinutes briefing, never the following train turn or a prior verdict."""
import argparse
import json
import re
from pathlib import Path

# Keep the action, polarity and object together. An unfamiliar continuation
# (e.g. a different team or a different reference point) needs review.
BENCH = (r'не (?:бронируйте|резервируйте|занимайте) (?:переднюю|первую) (?:скамью|скамейку)'
         r'(?: (?:для (?:своей|вашей) команды|за своей командой))?(?=[.,;:!?]|$)')
AGAIN = r'(?:снова|заново|повторно|еще раз)'
BOTTLES = (rf'не (?:(?:заполняйте|наполняйте) {AGAIN} стеклянные бутылки(?: водой)?'
           rf'|(?:заполняйте|наполняйте) стеклянные бутылки(?: водой)? {AGAIN}'
           rf'|наливайте {AGAIN} воду в стеклянные бутылки'
           rf'|наливайте воду в стеклянные бутылки {AGAIN})(?=[.,;:!?]|$)')

# Each group follows the frozen briefing: direction, quantity/time, prohibition.
# Prefer review of unfamiliar wording to accepting a noun without its relation.
FACTS = (
    (r'turn left at the blue door', r'поверните налево у синего дверного проема'),
    (r'collect (?:17|seventeen) printed maps', r'(?:соберите|возьмите) (?:17|семнадцать) печатных карт'),
    (r'do not use the (?:lift|elevator)', r'не используйте лифт'),

    (r'go upstairs from the rear courtyard', r'поднимитесь наверх из заднего дворика'),
    (r'leaves at (?:0?8[.:]45|eight forty five)', r'уходит в 0?8[:.]45'),
    (r'west gate is not open', r'западные ворота не открыты'),

    (r'stay on the right side', r'оставайтесь на правой стороне'),
    (r'limit is (?:26|twenty six) people', r'лимит на количество людей на мосту — 26 человек'),
    (r'do not gather at the midpoint', r'не собирайтесь в центре моста'),

    (r'go east along the canal', r'двигайтесь на восток вдоль канала'),
    (r'collect (?:14|fourteen) keys', r'(?:возьмите|соберите|получите) (?:14|четырнадцать) ключей'),
    (r'do not hand out the spare key', r'не раздавайте запасной ключ'),

    (r'turn right at the green kiosk', r'поверните направо у зеленого киоска'),
    (r'workshop mark(?:ed)? number (?:32|thirty two)', r'(?:рабочий участок|мастерск(?:ую|ая)) под номером 32'),
    (r'do not enter the loading area', r'не входите в зону погрузки'),

    (r'walk south along the fence', r'пройдите на юг вдоль забора'),
    (r'(?:240|two hundred and forty) met(?:er|re)s', r'240 метров'),
    (r'shortcut through the grass is not open', r'короткий путь через траву (?:сегодня )?(?:не ?проходим|закрыт)'),

    (r'walk down to the lower hall', r'спуститесь в нижний зал'),
    (r'starts at (?:quarter past (?:1|one)|13:15)', r'начнется в 13:15'),
    (r'do not reserve the front bench', BENCH),

    (r'use the north entrance', r'воспользуйтесь северным входом'),
    (r'keep (?:11|eleven) bottles', r'(?:оставьте|держите|сохраните) (?:11|одиннадцать) бутылок'),
    (r'do not refill the glass bottles', BOTTLES),

    (r'take the narrow path to the left of the pond', r'пройдите по узкому пути слева от пруда'),
    (r'look for the (?:38|thirty eight) tickets', r'ищите 38 билетов'),
    (r'do not count the yellow tickets', r'не учитывайте желтые билеты'),

    (r'leave by the eastern door', r'уходите через восточную дверь'),
    (r'wait (?:40|forty) seconds', r'подождите 40 секунд'),
    (r'do not lock the latch', r'не (?:запирайте ее на засов|закрывайте защелку)'),
)


LANDMARKS = r'сад и старую каменную стену'
SUBJECT = r'сад и старая каменная стена'
POSITION = r'(?:остаются|останутся|находятся|будут|должны (?:быть|оставаться))'
LEFT = (
    r'(?:keeping|keep) the garden and the old stone wall on your left',
    rf'(?:(?:оставьте|оставляйте|оставляя|держите) {LANDMARKS} слева(?: от себя)?'
    rf'|(?:оставьте|оставляйте|оставляя|держите) слева(?: от себя)? {LANDMARKS}'
    rf'|{SUBJECT} (?:{POSITION} )?слева от (?:вас|человека)'
    rf'|слева от вас (?:{POSITION} )?{SUBJECT})(?=[.,;:!?]|$)',
)


def unique(text, pattern):
    matches = re.finditer(r'\b(?:' + pattern + r')\b', text)
    match = next(matches, None)
    if not match or next(matches, None) or re.search(r'\b(?:not|не) $', text[:match.start()]):
        return None
    # A word boundary also occurs inside grouped numbers such as 1,240.
    if match[0][0].isdigit() and re.search(r"\d[\s.,'’]+$", text[:match.start()]):
        return None
    return match


def check_left(text, side):
    # This relation belongs after the distance and before the shortcut. Never
    # consume a D/Q/N slot or let a second, contradictory instruction cancel it.
    distance = unique(text, FACTS[16][side])
    shortcut = unique(text, FACTS[17][side])
    if not distance or not shortcut or distance.end() >= shortcut.start():
        return 'cannot locate the passage between 6Q and 6N'
    passage = text[distance.end():shortcut.start()]
    directions = (r'left|right', r'слева|справа|налево|направо')[side]
    references = re.findall(r'\b(?:' + directions + r')\b', passage)
    if len(references) != 1 or not unique(passage, LEFT[side]) or not unique(text, LEFT[side]):
        return f"keep BOTH the garden and the old stone wall on the walker's left: {passage.strip()[:180]!r}"
    return None


HINTS = {
    '7N': 'do not reserve the front bench for your team',
    '8N': 'do not refill the glass bottles (check repetition and material)',
}


def displayed(path):
    blocks = {'original': [], 'translation': []}
    rows = []
    completed = 0
    with path.open(encoding='utf-8') as events:
        for line in events:
            item = json.loads(line)
            if not isinstance(item, dict):
                raise ValueError('Expected a JSON event object')
            if item.get('id') != 'on-en300':
                continue
            if item['event'] == 'row':
                rows.append(item)
            elif item['event'] == 'screen-block':
                if item['field'] not in ('on-en300-original', 'on-en300-translation') or not isinstance(item['text'], str):
                    raise ValueError('Invalid screen block')
                blocks[item['field'].removeprefix('on-en300-')].append(item)
            elif item['event'] == 'case-complete':
                completed += 1
    if completed != 1 or len(rows) != 1 or rows[0]['status'] != 'COMPLETE':
        raise ValueError('Expected one completed on-en300 turn')
    for field, parts in blocks.items():
        offset = 0
        for ordinal, part in enumerate(parts):
            end = offset + len(part['text'].encode('utf-16-le')) // 2
            if (ordinal, offset, end) != (part['ordinal'], part['start'], part['end']):
                raise ValueError(f'Non-contiguous {field} block {ordinal}')
            offset = end
        text = ''.join(part['text'] for part in parts)
        if not text.strip() or text != rows[0][field]:
            raise ValueError(f'Displayed {field} does not match the completed row')
        yield field, ' '.join(text.lower().replace('ё', 'е').split())


def failures(text, side):
    # Keep the largest ordered subset. One instruction moved to the end
    # should not make every following instruction look incorrect.
    ordered = []
    for index, patterns in enumerate(FACTS):
        match = unique(text, patterns[side])
        if match:
            earlier = (chain for end, chain in ordered if end <= match.start())
            chain = max(earlier, key=len, default=()) + (index,)
            ordered.append((match.end(), chain))
    kept = max((chain for _, chain in ordered), key=len, default=())
    for index in range(len(FACTS)):
        if index not in kept:
            yield f'{index // 3 + 1}{"DQN"[index % 3]}'


def grade(path, controls):
    if len(FACTS) != 30:
        raise ValueError('Expected ten groups of three protected facts')
    passed = True
    for side, (field, text) in enumerate(list(displayed(path))):
        missed = set(failures(text, side))
        print(f'{field}: {len(FACTS) - len(missed)}/{len(FACTS)}', 'FAIL ' + ', '.join(sorted(missed)) if missed else 'PASS')
        for key in sorted(missed):
            label = dict(D='direction', Q='quantity/time', N='prohibition')[key[-1]]
            print(f'  REVIEW {key}: section {key[:-1]}, {HINTS.get(key, label)}')
        issue = check_left(text, side)
        print(f'{field} 6-left:', 'REVIEW ' + issue if issue else 'PASS')
        if missed or issue:
            passed = False
        if controls and field == 'translation':
            for key, before, after in (
                ('1D', 'налево', 'направо'),
                ('1Q', '17 печатных', '71 печатных'),
                ('1N', 'не используйте лифт', 'используйте лифт'),
                ('4Q', 'возьмите 14 ключей', 'выбросьте 14 ключей'),
                ('8Q', 'оставьте одиннадцать бутылок', 'выбросьте одиннадцать бутылок'),
            ):
                changed = text.replace(before, after, 1)
                if key in missed or set(failures(changed, side)) != missed | {key}:
                    raise ValueError(f'Negative control not discriminating: {key}')
            print('PASS: five independent controls: direction, number, polarity, collect keys, keep bottles')
    return 0 if passed else 1


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('events', type=Path)
    parser.add_argument('--controls', action='store_true', help='Also mutate known-good run3 phrases in memory')
    args = parser.parse_args()
    try:
        raise SystemExit(grade(args.events, args.controls))
    except (OSError, KeyError, ValueError, TypeError) as error:
        parser.error(f'Invalid evidence or control: {error}')
