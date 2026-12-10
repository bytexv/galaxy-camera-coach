"""Check vote isolation, candidate interchange and source-group safeguards."""
import unittest
from collections import defaultdict

import numpy as np

from pilot import collect, features, fit, make_split


class PilotTest(unittest.TestCase):
    def test_swapping_candidates_and_truth_preserves_fit(self):
        a = np.array([2, 8, 9, 5], dtype=float)
        b = np.array([4, 7, 6, 2], dtype=float)
        w = np.full(4, 10)
        x = features(a, b, w, w) - features(b, a, w, w)
        truth = np.array([1., 1., -1., 1.])
        weights = np.ones(4)
        np.testing.assert_allclose(fit(x, truth, weights), fit(-x, -truth, weights))
        beta = fit(x, truth, weights)
        np.testing.assert_allclose((-x) @ beta, -(x @ beta))

    def test_held_out_labels_do_not_determine_groups(self):
        def evidence(vote_a, vote_b):
            scene = {'flickr_photo_id': 58, 'url': 'https://example.test/test.jpg',
                     'crops':[{'crop_0':[10,20,50,50], 'crop_1':[12,17,50,50],
                               'vote_for_0':vote_a,'vote_for_1':vote_b}]}
            rows, keys, _ = collect([scene])
            folds, _, _ = make_split({'58'}, keys, [])
            return rows[0][:-2], folds
        self.assertEqual(evidence(5, 0), evidence(1, 4))

    def test_shared_author_and_duplicate_digest_form_one_group(self):
        meta = [{'fcdb_photo_id':'1','AuthorProfileURL':'https://example.test/A/', 'OriginalMD5':'p'},
                {'fcdb_photo_id':'2','AuthorProfileURL':'https://example.test/a', 'OriginalMD5':'q'},
                {'fcdb_photo_id':'3','AuthorProfileURL':'https://example.test/b', 'OriginalMD5':'q'}]
        grouped, known, repeats = make_split({'1','2','3','4'},defaultdict(list),meta)
        self.assertEqual(grouped['1'], grouped['3'])
        self.assertNotEqual(grouped['1'][1], grouped['4'][1])
        self.assertEqual(known, {'1','2','3'})
        self.assertEqual(repeats, {'AuthorProfileURL':1, 'OriginalMD5':1})


if __name__ == '__main__':
    unittest.main()
