package org.sahara;

import static org.sahara.Model.*;
import java.nio.ByteBuffer;
import java.util.*;
import java.util.stream.IntStream;

final class DeliveryPlan {
    private DeliveryPlan() {}

    static List<Intake> divide(Intake intake,int count) {
        if (intake.routes()!=null || count<2 || count>4 || count>intake.quantity()
                || intake.item()==Item.BED_NIGHT || intake.item()==Item.PASSENGER_SEAT)
            throw new Failure(400,"Choose two to four deliveries for divisible goods, with at least one unit each.");
        if (intake.label().strip().length()>74)
            throw new Failure(400,"Use at most 74 characters in the title for multiple deliveries.");
        return IntStream.range(0,count).mapToObj(i->new Intake(intake.item(),
            intake.label().strip()+" · "+(i+1)+"/"+count,intake.location(),
            intake.quantity()/count+(i<intake.quantity()%count?1:0),intake.radiusKm(),intake.priority())).toList();
    }

    // The same batch retry must map to the same individual command keys.
    static UUID memberKey(UUID key,int index) {
        ByteBuffer bytes=ByteBuffer.wrap(HexFormat.of().parseHex(Security.digest("delivery:"+key+":"+index)));
        return new UUID(bytes.getLong(),bytes.getLong());
    }
}
