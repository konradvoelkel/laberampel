from laberampel_research.share_error import matched_share_error


def test_perfect_hypothesis_scores_zero():
    ref = [("A", 0.0, 10.0), ("B", 10.0, 15.0)]
    hyp = [("S1", 0.0, 10.0), ("S0", 10.0, 15.0)]
    mean, worst = matched_share_error(hyp, ref)
    assert mean == 0.0 and worst == 0.0


def test_labels_are_matched_by_overlap_not_by_share_size():
    # Two slots with exactly the right *amounts* but swapped identities in time: the sorted-share
    # comparison would score this as perfect; overlap matching must not.
    ref = [("A", 0.0, 10.0), ("B", 10.0, 15.0)]
    hyp = [("S0", 0.0, 5.0), ("S1", 5.0, 15.0)]  # S1 has 10 s but only 5 s of it is A
    mean, worst = matched_share_error(hyp, ref)
    assert worst > 0.3


def test_missing_speaker_counts_as_full_share_lost():
    ref = [("A", 0.0, 10.0), ("B", 10.0, 15.0)]
    hyp = [("S0", 0.0, 15.0)]
    mean, worst = matched_share_error(hyp, ref)
    # B (1/3 of talk) is unmatched -> error 1/3; A matched to S0 -> |1.0 - 2/3| = 1/3
    assert abs(worst - 1 / 3) < 0.02
