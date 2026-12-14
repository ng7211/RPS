package replication;

import common.dtos.GameState;

/**
 *Wird informiert, wenn ein Update eines anderen Servers den lokalen Zustand verändert hat.
 */
public interface ReplicaChangeListener {
    void onRemoteChange(GameState before, GameState after);
}
