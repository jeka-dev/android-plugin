package com.example.greeting;

import android.content.Context;
import android.view.LayoutInflater;
import android.widget.TextView;
import androidx.core.content.ContextCompat;

/**
 * Greets people, with the resources of this library and of AndroidX.
 */
public final class Greeter {

    private final Context context;

    public Greeter(Context context) {
        this.context = context;
    }

    public String greet(String name) {
        return context.getString(R.string.greeting, Names.capitalize(name));
    }

    public TextView greetingView(String name) {
        TextView view = (TextView) LayoutInflater.from(context).inflate(R.layout.greeting_view, null);
        view.setText(greet(name));
        view.setTextColor(ContextCompat.getColor(context, R.color.greeting_text));
        // A resource of a dependency, through its own R class
        view.setTag(androidx.appcompat.R.id.title, name);
        return view;
    }

}
