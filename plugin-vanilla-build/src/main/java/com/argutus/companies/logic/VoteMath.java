package com.argutus.companies.logic;

/** Majority arithmetic for pushout votes and strike calls (SPEC sections 4, 9). Pure. */
public final class VoteMath {

    private VoteMath() {
    }

    /** Votes needed for a strict majority of the given electorate size. */
    public static int majorityOf(int electorate) {
        if (electorate <= 0) {
            return 1;
        }
        return electorate / 2 + 1;
    }

    /** Whether the vote passes: yes-votes form a strict majority of the electorate. */
    public static boolean passes(int yesVotes, int electorate) {
        return yesVotes >= majorityOf(electorate);
    }
}
