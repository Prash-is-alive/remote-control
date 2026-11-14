import unittest

from backend.services.youtube import parse_video_id

ID = 'dQw4w9WgXcQ'


class ParseVideoIdTest(unittest.TestCase):
    def test_accepted_forms(self):
        for text in [
            ID,
            f'https://www.youtube.com/watch?v={ID}',
            f'https://youtube.com/watch?v={ID}&t=42s&list=PL123',
            f'https://m.youtube.com/watch?v={ID}',
            f'https://music.youtube.com/watch?v={ID}&feature=share',
            f'https://youtu.be/{ID}',
            f'https://youtu.be/{ID}?si=abcdef&t=10',
            f'youtu.be/{ID}',
            f'www.youtube.com/watch?v={ID}',
            f'https://www.youtube.com/shorts/{ID}',
            f'https://www.youtube.com/live/{ID}?feature=share',
            f'https://www.youtube.com/embed/{ID}',
            f'https://www.youtube-nocookie.com/embed/{ID}',
            f'Check this out! https://youtu.be/{ID} so good',
            f'  {ID}  ',
        ]:
            with self.subTest(text=text):
                self.assertEqual(parse_video_id(text), ID)

    def test_rejected(self):
        for text in [
            '',
            None,
            'hello world',
            'https://www.youtube.com/',
            'https://www.youtube.com/@somechannel',
            'https://www.youtube.com/playlist?list=PL123',
            'https://vimeo.com/123456789',
            f'https://example.com/watch?v={ID}',
            'https://youtu.be/short',
        ]:
            with self.subTest(text=text):
                self.assertIsNone(parse_video_id(text))


if __name__ == '__main__':
    unittest.main()
