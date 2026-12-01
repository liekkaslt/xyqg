package org.javaup.recovery;

import org.javaup.seckill.Reservation;

public interface ReplaySender { String send(ReplayTask task,Reservation reservation) throws Exception; }
