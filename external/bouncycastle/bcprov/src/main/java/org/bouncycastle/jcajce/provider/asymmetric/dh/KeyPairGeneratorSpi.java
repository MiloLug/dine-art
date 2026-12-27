package org.bouncycastle.jcajce.provider.asymmetric.dh;

import java.lang.ref.PerApp;
import java.security.InvalidAlgorithmParameterException;
import java.security.KeyPair;
import java.security.SecureRandom;
import java.security.spec.AlgorithmParameterSpec;
import java.util.Hashtable;

import javax.crypto.spec.DHParameterSpec;

import org.bouncycastle.crypto.AsymmetricCipherKeyPair;
import org.bouncycastle.crypto.CryptoServicesRegistrar;
import org.bouncycastle.crypto.generators.DHBasicKeyPairGenerator;
import org.bouncycastle.crypto.generators.DHParametersGenerator;
import org.bouncycastle.crypto.params.DHKeyGenerationParameters;
import org.bouncycastle.crypto.params.DHParameters;
import org.bouncycastle.crypto.params.DHPrivateKeyParameters;
import org.bouncycastle.crypto.params.DHPublicKeyParameters;
import org.bouncycastle.jcajce.provider.asymmetric.util.PrimeCertaintyCalculator;
import org.bouncycastle.jcajce.spec.DHDomainParameterSpec;
import org.bouncycastle.jce.provider.BouncyCastleProvider;
import org.bouncycastle.util.Integers;

public class KeyPairGeneratorSpi
    extends java.security.KeyPairGenerator
{
    // The parameters alone, by strength: each generator makes its keys from its own random.
    private static final PerApp<Hashtable> PARAMS = new PerApp<Hashtable>() {
        @Override protected Hashtable make() {
            return new Hashtable();
        }
        @Override protected void close(Hashtable params) {}
    };

    DHKeyGenerationParameters param;
    DHBasicKeyPairGenerator engine = new DHBasicKeyPairGenerator();
    int strength = 2048;
    SecureRandom random = CryptoServicesRegistrar.getSecureRandom();
    boolean initialised = false;

    public KeyPairGeneratorSpi()
    {
        super("DH");
    }

    public void initialize(
        int strength,
        SecureRandom random)
    {
        this.strength = strength;
        this.random = random;
        this.initialised = false;
    }

    public void initialize(
        AlgorithmParameterSpec params,
        SecureRandom random)
        throws InvalidAlgorithmParameterException
    {
        if (!(params instanceof DHParameterSpec))
        {
            throw new InvalidAlgorithmParameterException("parameter object not a DHParameterSpec");
        }
        DHParameterSpec dhParams = (DHParameterSpec)params;

        try
        {
            param = convertParams(random, dhParams);
        }
        catch (IllegalArgumentException e)
        {
            throw new InvalidAlgorithmParameterException(e.getMessage(), e);
        }
        
        engine.init(param);
        initialised = true;
    }

    private DHKeyGenerationParameters convertParams(SecureRandom random, DHParameterSpec dhParams)
    {
        // BEGIN Android-removed: Don't special-case DHDomainParameterSpec
        // When DHDomainParameterSpec is special-cased here, it supplies a value for q that
        // ultimately results in a smaller value of x, which runs afoul of the Wycheproof test
        // com.google.security.wycheproof.DhTest.testKeyPairGenerator().  See the docs in DhTest
        // for more details of why that requirement is made.
        //
        // While we believe this code would be safe (and likely somewhat faster), in the interest
        // of being conservative we've disabled it to preserve the old behavior that also passes
        // the Wycheproof test.
        /*
        if (dhParams instanceof DHDomainParameterSpec)
        {
            return new DHKeyGenerationParameters(random, ((DHDomainParameterSpec)dhParams).getDomainParameters());
        }
        */
        // END Android-removed: Don't special-case DHDomainParameterSpec
        return new DHKeyGenerationParameters(random, new DHParameters(dhParams.getP(), dhParams.getG(), null, dhParams.getL()));
    }

    public KeyPair generateKeyPair()
    {
        if (!initialised)
        {
            DHParameterSpec dhParams = BouncyCastleProvider.CONFIGURATION.getDHDefaultParameters(strength);

            if (dhParams != null)
            {
                param = convertParams(random, dhParams);
            }
            else
            {
                Integer paramStrength = Integers.valueOf(strength);
                Hashtable params = PARAMS.get();
                DHParameters parameters;

                synchronized (params)
                {
                    parameters = (DHParameters)params.get(paramStrength);
                    if (parameters == null)
                    {
                        DHParametersGenerator pGen = new DHParametersGenerator();

                        pGen.init(strength, PrimeCertaintyCalculator.getDefaultCertainty(strength), random);

                        parameters = pGen.generateParameters();
                        params.put(paramStrength, parameters);
                    }
                }
                param = new DHKeyGenerationParameters(random, parameters);
            }

            engine.init(param);

            initialised = true;
        }

        AsymmetricCipherKeyPair pair = engine.generateKeyPair();
        DHPublicKeyParameters pub = (DHPublicKeyParameters)pair.getPublic();
        DHPrivateKeyParameters priv = (DHPrivateKeyParameters)pair.getPrivate();

        return new KeyPair(new BCDHPublicKey(pub), new BCDHPrivateKey(priv));
    }
}
