import unittest

import numpy as np

from fit import predict, train


class PairwiseChecks(unittest.TestCase):
    def setUp(self):
        self.data=[
            {"scene_id":"a","diff":np.array([.7,-.1]),"fraction":.8},
            {"scene_id":"a","diff":np.array([-.3,.2]),"fraction":.4},
            {"scene_id":"b","diff":np.array([.2,.8]),"fraction":.6},
        ]

    def test_swapping_pairs_and_votes_preserves_weights(self):
        swapped=[dict(r,diff=-r["diff"],fraction=1-r["fraction"]) for r in self.data]
        np.testing.assert_allclose(train(self.data),train(swapped),atol=1e-12)

    def test_duplicate_scene_does_not_gain_extra_weight(self):
        repeated=self.data+[r.copy() for r in self.data if r["scene_id"]=="a"]
        np.testing.assert_allclose(train(self.data),train(repeated),atol=1e-12)

    def test_identical_views_tie_and_scores_reverse(self):
        frozen=train(self.data)
        rows=[{"diff":np.zeros(2)},{"diff":np.array([.1,.9])},{"diff":np.array([-.1,-.9])}]
        predict(rows,frozen)
        self.assertEqual(0,rows[0]["prediction"])
        self.assertAlmostEqual(rows[1]["logit"],-rows[2]["logit"])


if __name__=="__main__":
    unittest.main()
