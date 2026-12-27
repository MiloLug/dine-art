package org.bouncycastle.asn1.x9;

import java.lang.ref.PerApp;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.bouncycastle.math.ec.ECCurve;

/**
 * A holding class that allows for X9ECParameters to be lazily constructed.
 */
public abstract class X9ECParametersHolder
{
    // BEGIN ATL-changed: each run of an app has its own: anybody can store a table of multiples on a
    // base point, and signatures are checked with it.
    private static final PerApp<Map<X9ECParametersHolder, Made>> MADE = new PerApp<Map<X9ECParametersHolder, Made>>()
    {
        @Override protected Map<X9ECParametersHolder, Made> make()
        {
            return new ConcurrentHashMap<X9ECParametersHolder, Made>();
        }

        @Override protected void close(Map<X9ECParametersHolder, Made> made) {}
    };

    private static class Made
    {
        ECCurve curve;
        X9ECParameters params;
    }

    private Made made()
    {
        return MADE.get().computeIfAbsent(this, holder -> new Made());
    }

    public ECCurve getCurve()
    {
        Made made = made();
        synchronized (made)
        {
            if (made.curve == null)
            {
                made.curve = createCurve();
            }

            return made.curve;
        }
    }

    public X9ECParameters getParameters()
    {
        Made made = made();
        synchronized (made)
        {
            if (made.params == null)
            {
                made.params = createParameters();
            }

            return made.params;
        }
    }
    // END ATL-changed

    protected ECCurve createCurve()
    {
        return createParameters().getCurve();
    }

    protected abstract X9ECParameters createParameters();
}
